/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

import aws.sdk.kotlin.runtime.auth.credentials.AssumeRoleParameters
import aws.sdk.kotlin.runtime.auth.credentials.DefaultChainCredentialsProvider
import aws.sdk.kotlin.runtime.auth.credentials.StaticCredentialsProvider
import aws.sdk.kotlin.runtime.auth.credentials.StsAssumeRoleCredentialsProvider
import aws.smithy.kotlin.runtime.auth.awscredentials.CredentialsProvider
import aws.smithy.kotlin.runtime.http.engine.crt.CrtHttpEngine
import aws.smithy.kotlin.runtime.net.url.Url
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfigurationProvider
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfigurationProvider
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.command.object_storage.ObjectStorageUploadConfigurationProvider
import io.airbyte.cdk.load.command.s3.S3BucketConfigurationProvider
import io.airbyte.cdk.load.file.s3.S3Client
import io.airbyte.cdk.load.file.s3.S3ClientFactory
import io.airbyte.cdk.load.file.s3.S3KotlinClient
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import jakarta.inject.Singleton

@Factory
class S3V2ClientFactory(
    private val arnRole: AWSArnRoleConfigurationProvider,
    private val keyConfig: AWSAccessKeyConfigurationProvider,
    private val bucketConfig: S3BucketConfigurationProvider,
    private val assumeRoleCredentials: AwsAssumeRoleCredentials?,
    private val featureFlags: Set<FeatureFlag>,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        fun <T> make(
            config: T,
            assumeRoleCredentials: AwsAssumeRoleCredentials?,
            featureFlags: Set<FeatureFlag> = emptySet(),
        ): S3Client
            where
                T : S3BucketConfigurationProvider,
                T : AWSAccessKeyConfigurationProvider,
                T : AWSArnRoleConfigurationProvider,
                T : ObjectStorageUploadConfigurationProvider =
            S3V2ClientFactory(config, config, config, assumeRoleCredentials, featureFlags).make()

        internal fun resolveCredentialsProvider(
            keyConfig: AWSAccessKeyConfiguration,
            arnRoleConfig: AWSArnRoleConfiguration,
            assumeRoleCredentials: AwsAssumeRoleCredentials?,
            featureFlags: Set<FeatureFlag>,
        ): CredentialsProvider {
            val isCloud = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
            return if (keyConfig.accessKeyId != null) {
                StaticCredentialsProvider {
                    accessKeyId = keyConfig.accessKeyId
                    secretAccessKey = keyConfig.secretAccessKey
                }
            } else if (arnRoleConfig.roleArn != null) {
                val accessKey = assumeRoleCredentials?.accessKey?.takeIf { it.isNotBlank() }
                val secretKey = assumeRoleCredentials?.secretKey?.takeIf { it.isNotBlank() }
                val externalId = assumeRoleCredentials?.externalId?.takeIf { it.isNotBlank() }
                if (isCloud && (accessKey == null || secretKey == null || externalId == null)) {
                    throw ConfigErrorException(ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE)
                }
                val bootstrapCredentialsProvider: CredentialsProvider =
                    if (accessKey != null && secretKey != null) {
                        StaticCredentialsProvider {
                            accessKeyId = accessKey
                            secretAccessKey = secretKey
                        }
                    } else {
                        DefaultChainCredentialsProvider()
                    }
                val assumeRoleParams =
                    AssumeRoleParameters(
                        roleArn = arnRoleConfig.roleArn!!,
                        roleSessionName = S3ClientFactory.AIRBYTE_STS_SESSION_NAME,
                        externalId = externalId,
                    )
                StsAssumeRoleCredentialsProvider(
                    bootstrapCredentialsProvider = bootstrapCredentialsProvider,
                    assumeRoleParameters = assumeRoleParams,
                )
            } else {
                if (isCloud) {
                    throw ConfigErrorException(CLOUD_CREDENTIALS_REQUIRED_MESSAGE)
                }
                DefaultChainCredentialsProvider()
            }
        }
    }

    @Singleton
    @Replaces(S3Client::class)
    fun make(): S3Client {
        log.info { "Creating S3 client using Kotlin SDK" }

        val credsProvider =
            resolveCredentialsProvider(
                keyConfig = keyConfig.awsAccessKeyConfiguration,
                arnRoleConfig = arnRole.awsArnRoleConfiguration,
                assumeRoleCredentials = assumeRoleCredentials,
                featureFlags = featureFlags,
            )

        val s3SdkClient =
            aws.sdk.kotlin.services.s3.S3Client {
                region = bucketConfig.s3BucketConfiguration.s3BucketRegion
                credentialsProvider = credsProvider
                endpointUrl =
                    bucketConfig.s3BucketConfiguration.s3Endpoint?.let {
                        if (it.isNotBlank()) {
                            Url.parse(it)
                        } else null
                    }
                httpClient(CrtHttpEngine)
                forcePathStyle = true
            }

        return S3KotlinClient(
            s3SdkClient,
            bucketConfig.s3BucketConfiguration,
        )
    }
}
