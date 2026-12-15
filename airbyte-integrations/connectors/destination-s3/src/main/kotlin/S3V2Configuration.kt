/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationCatalog
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfigurationProvider
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfigurationProvider
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.command.object_storage.ObjectStorageCompressionConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStorageCompressionConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStorageFormatConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStorageFormatConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStoragePathConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStoragePathConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStorageUploadConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStorageUploadConfigurationProvider
import io.airbyte.cdk.load.command.s3.S3BucketConfiguration
import io.airbyte.cdk.load.command.s3.S3BucketConfigurationProvider
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import java.io.OutputStream

private const val DEFAULT_MAX_MEMORY_RESERVED_FOR_PARTS = 0.4
private const val FILE_DEFAULT_MAX_MEMORY_RESERVED_FOR_PARTS = 0.2

data class S3V2Configuration<T : OutputStream>(
    // Client-facing configuration
    override val awsAccessKeyConfiguration: AWSAccessKeyConfiguration,
    override val awsArnRoleConfiguration: AWSArnRoleConfiguration,
    override val s3BucketConfiguration: S3BucketConfiguration,
    override val objectStoragePathConfiguration: ObjectStoragePathConfiguration,
    override val objectStorageFormatConfiguration: ObjectStorageFormatConfiguration,
    override val objectStorageCompressionConfiguration: ObjectStorageCompressionConfiguration<T>,

    // Internal configuration
    override val objectStorageUploadConfiguration: ObjectStorageUploadConfiguration =
        ObjectStorageUploadConfiguration(),
    override val numProcessRecordsWorkers: Int = 1,

    // ObjectLoader-specific configuration
    val numPartWorkers: Int = 2,
    val numUploadWorkers: Int = 5,
    val maxMemoryRatioReservedForParts: Double = DEFAULT_MAX_MEMORY_RESERVED_FOR_PARTS,
    val objectSizeBytes: Long = 200L * 1024 * 1024,
    val partSizeBytes: Long = 20L * 1024 * 1024,
) :
    DestinationConfiguration(),
    AWSAccessKeyConfigurationProvider,
    AWSArnRoleConfigurationProvider,
    S3BucketConfigurationProvider,
    ObjectStoragePathConfigurationProvider,
    ObjectStorageFormatConfigurationProvider,
    ObjectStorageUploadConfigurationProvider,
    ObjectStorageCompressionConfigurationProvider<T>

const val CLOUD_CREDENTIALS_REQUIRED_MESSAGE =
    "On Airbyte Cloud, provide an Access Key ID and a Secret Access Key, or a Role ARN."

const val ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE =
    "S3 IAM role authentication is unavailable for this destination because " +
        "role-assumption credentials are missing. Provide an Access Key ID and Secret Access Key instead."

@Singleton
class S3V2ConfigurationFactory(
    private val destinationCatalog: DestinationCatalog,
    private val featureFlags: Set<FeatureFlag>,
    private val assumeRoleCredentials: AwsAssumeRoleCredentials?,
) : DestinationConfigurationFactory<S3V2Specification, S3V2Configuration<*>> {
    override fun makeWithoutExceptionHandling(pojo: S3V2Specification): S3V2Configuration<*> {
        // Without an access key or a role, the S3 client uses the AWS default credential chain,
        // which belongs to whoever operates the deployment. On Airbyte Cloud that is not the user.
        val isCloud = featureFlags.contains(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
        val (accessKeyConfiguration, arnRoleConfiguration) = resolveCredentials(pojo, isCloud)
        if (
            isCloud &&
                accessKeyConfiguration.accessKeyId == null &&
                arnRoleConfiguration.roleArn != null &&
                !hasCompleteAssumeRoleCredentials()
        ) {
            throw ConfigErrorException(ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE)
        }
        return S3V2Configuration(
            awsAccessKeyConfiguration = accessKeyConfiguration,
            awsArnRoleConfiguration = arnRoleConfiguration,
            s3BucketConfiguration = pojo.toS3BucketConfiguration(),
            objectStoragePathConfiguration = pojo.toObjectStoragePathConfiguration(),
            objectStorageFormatConfiguration = pojo.toObjectStorageFormatConfiguration(),
            objectStorageCompressionConfiguration = pojo.toCompressionConfiguration(),
            maxMemoryRatioReservedForParts =
                if (destinationCatalog.streams.any { it.isFileBased }) {
                    FILE_DEFAULT_MAX_MEMORY_RESERVED_FOR_PARTS
                } else {
                    DEFAULT_MAX_MEMORY_RESERVED_FOR_PARTS
                },
        )
    }

    private fun resolveCredentials(
        pojo: S3V2Specification,
        isCloud: Boolean,
    ): Pair<AWSAccessKeyConfiguration, AWSArnRoleConfiguration> {
        return when (val auth = pojo.awsAuthentication) {
            is AwsAuthentication.AccessKey -> {
                if (auth.accessKeyId.isNullOrBlank() || auth.secretAccessKey.isNullOrBlank()) {
                    throw ConfigErrorException(
                        "Access Key authentication requires both AWS keys. Enter the Access Key ID and Secret Access Key.",
                    )
                }
                AWSAccessKeyConfiguration(auth.accessKeyId, auth.secretAccessKey) to
                    AWSArnRoleConfiguration(null)
            }
            is AwsAuthentication.IamRole -> {
                val roleArn =
                    auth.roleArn?.takeUnless(String::isBlank)
                        ?: throw ConfigErrorException(
                            "IAM Role authentication requires a role. Enter the Role ARN.",
                        )
                AWSAccessKeyConfiguration(null, null) to AWSArnRoleConfiguration(roleArn)
            }
            is AwsAuthentication.Default -> {
                if (isCloud) {
                    throw ConfigErrorException(CLOUD_CREDENTIALS_REQUIRED_MESSAGE)
                }
                AWSAccessKeyConfiguration(null, null) to AWSArnRoleConfiguration(null)
            }
            null -> {
                val hasAccessKey =
                    !pojo.accessKeyId.isNullOrBlank() && !pojo.secretAccessKey.isNullOrBlank()
                val hasRole = !pojo.roleArn.isNullOrBlank()
                if (isCloud && !hasAccessKey && !hasRole) {
                    throw ConfigErrorException(CLOUD_CREDENTIALS_REQUIRED_MESSAGE)
                }
                // The S3 client uses static credentials whenever the access key ID is not null,
                // even an empty one, and then ignores the role.
                val accessKeyConfiguration =
                    if (isCloud && hasRole && !hasAccessKey) {
                        AWSAccessKeyConfiguration(accessKeyId = null, secretAccessKey = null)
                    } else {
                        pojo.toAWSAccessKeyConfiguration()
                    }
                accessKeyConfiguration to pojo.toAWSArnRoleConfiguration()
            }
        }
    }

    private fun hasCompleteAssumeRoleCredentials(): Boolean {
        val bootstrapCredentials = assumeRoleCredentials ?: return false
        return bootstrapCredentials.accessKey.isNotBlank() &&
            bootstrapCredentials.secretKey.isNotBlank() &&
            bootstrapCredentials.externalId.isNotBlank()
    }
}

@Suppress("UNCHECKED_CAST")
@Factory
class S3V2ConfigurationProvider<T : OutputStream>(private val config: DestinationConfiguration) {
    @Singleton
    fun get(): S3V2Configuration<T> {
        return config as S3V2Configuration<T>
    }
}
