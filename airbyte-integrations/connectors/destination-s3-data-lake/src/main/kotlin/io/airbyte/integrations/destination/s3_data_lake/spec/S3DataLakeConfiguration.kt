/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfigurationProvider
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfigurationProvider
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.util.UUID

const val DEFAULT_CATALOG_NAME = "airbyte"
const val DEFAULT_MAIN_BRANCH = "main"
const val DEFAULT_STAGING_BRANCH = "airbyte_staging"
const val TEST_TABLE = "airbyte_test_table"

fun generateStagingBranchName(stream: DestinationStream): String {
    val branchKey =
        listOf(
                stream.mappedDescriptor.namespace.orEmpty(),
                stream.mappedDescriptor.name,
                stream.generationId.toString(),
                stream.minimumGenerationId.toString(),
            )
            .joinToString(":")
    val suffix =
        UUID.nameUUIDFromBytes(branchKey.toByteArray(StandardCharsets.UTF_8))
            .toString()
            .replace("-", "_")
    return "${DEFAULT_STAGING_BRANCH}_$suffix"
}

data class S3DataLakeConfiguration(
    override val awsAccessKeyConfiguration: AWSAccessKeyConfiguration,
    override val s3BucketConfiguration: S3BucketConfiguration,
    override val icebergCatalogConfiguration: IcebergCatalogConfiguration,
    val flushBatchSizeMb: Long?,
    val normalizeColumnNames: Boolean = false,
) :
    DestinationConfiguration(),
    AWSAccessKeyConfigurationProvider,
    IcebergCatalogConfigurationProvider,
    S3BucketConfigurationProvider {

    object Defaults {
        const val MIN_FLUSH_BATCH_SIZE_MB = 1L
        const val FLUSH_BATCH_SIZE_MB = 200L
        const val MAX_FLUSH_BATCH_SIZE_MB = 500L
    }

    val resolvedFlushBatchSizeBytes: Long
        get() {
            val mb = flushBatchSizeMb ?: Defaults.FLUSH_BATCH_SIZE_MB
            require(mb >= Defaults.MIN_FLUSH_BATCH_SIZE_MB) {
                "flush_batch_size_mb must be at least ${Defaults.MIN_FLUSH_BATCH_SIZE_MB}, got $mb"
            }
            require(mb <= Defaults.MAX_FLUSH_BATCH_SIZE_MB) {
                "flush_batch_size_mb must be at most ${Defaults.MAX_FLUSH_BATCH_SIZE_MB}, got $mb"
            }
            return mb * 1024L * 1024L
        }
}

internal const val CLOUD_CREDENTIALS_REQUIRED_MESSAGE =
    "Airbyte Cloud does not support default AWS credentials. In AWS Authentication, select Access Key or IAM Role."

@Singleton
class S3DataLakeConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<S3DataLakeSpecification, S3DataLakeConfiguration> {

    constructor() : this(emptySet())

    override fun makeWithoutExceptionHandling(
        pojo: S3DataLakeSpecification,
    ): S3DataLakeConfiguration {
        val catalog = pojo.toIcebergCatalogConfiguration()
        val glue = catalog.catalogConfiguration as? GlueCatalogConfiguration
        val auth = pojo.awsAuthentication ?: legacyAuthentication(pojo, glue)
        if (glue == null && auth !is AwsAuthentication.AccessKey) {
            throw ConfigErrorException(
                "The ${pojo.catalogType.catalogType.catalogTypeName} catalog requires AWS access keys for S3. " +
                    "In AWS Authentication, select Access Key and enter both keys.",
            )
        }
        if (
            auth is AwsAuthentication.Default &&
                FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
        ) {
            throw ConfigErrorException(CLOUD_CREDENTIALS_REQUIRED_MESSAGE)
        }

        val keys =
            if (auth is AwsAuthentication.AccessKey) {
                if (auth.accessKeyId.isNullOrBlank() || auth.secretAccessKey.isNullOrBlank()) {
                    throw ConfigErrorException(
                        "Access Key authentication requires both AWS keys. Enter the AWS Access Key ID and AWS Secret Access Key.",
                    )
                }
                AWSAccessKeyConfiguration(auth.accessKeyId, auth.secretAccessKey)
            } else {
                AWSAccessKeyConfiguration(null, null)
            }
        val roleArn =
            if (auth is AwsAuthentication.IamRole) {
                auth.roleArn?.takeUnless(String::isBlank)
                    ?: throw ConfigErrorException(
                        "IAM Role authentication requires a role. Enter the Role ARN.",
                    )
            } else {
                null
            }
        return S3DataLakeConfiguration(
            awsAccessKeyConfiguration = keys,
            s3BucketConfiguration = pojo.toS3BucketConfiguration(),
            icebergCatalogConfiguration =
                catalog.copy(
                    mainBranchName = catalog.mainBranchName.ifBlank { DEFAULT_MAIN_BRANCH },
                    catalogConfiguration =
                        glue?.copy(awsArnRoleConfiguration = AWSArnRoleConfiguration(roleArn))
                            ?: catalog.catalogConfiguration,
                ),
            flushBatchSizeMb = pojo.flushBatchSizeMb,
            normalizeColumnNames = pojo.normalizeColumnNames ?: false,
        )
    }

    private fun legacyAuthentication(
        pojo: S3DataLakeSpecification,
        glue: GlueCatalogConfiguration?,
    ): AwsAuthentication {
        val roleArn = glue?.awsArnRoleConfiguration?.roleArn
        return when {
            !roleArn.isNullOrBlank() -> AwsAuthentication.IamRole(roleArn)
            !pojo.accessKeyId.isNullOrBlank() && !pojo.secretAccessKey.isNullOrBlank() ->
                AwsAuthentication.AccessKey(pojo.accessKeyId, pojo.secretAccessKey)
            else -> AwsAuthentication.Default()
        }
    }
}

@Factory
class S3DataLakeConfigurationProvider(private val config: DestinationConfiguration) {
    @Singleton
    fun get(): S3DataLakeConfiguration {
        return config as S3DataLakeConfiguration
    }
}
