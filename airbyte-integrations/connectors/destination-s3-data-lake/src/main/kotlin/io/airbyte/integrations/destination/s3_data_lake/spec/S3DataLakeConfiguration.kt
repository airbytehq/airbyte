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
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfigurationProvider
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.util.UUID

const val DEFAULT_CATALOG_NAME = "airbyte"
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

internal const val GLUE_CREDENTIALS_REQUIRED_MESSAGE =
    "The Glue catalog on Airbyte Cloud requires AWS credentials. Enter both the AWS Access Key " +
        "ID and the AWS Secret Access Key, or enter a Role ARN."

@Singleton
class S3DataLakeConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<S3DataLakeSpecification, S3DataLakeConfiguration> {

    constructor() : this(emptySet())

    /**
     * Builds the configuration from the connector config.
     *
     * - On Airbyte Cloud, rejects a Glue catalog that has no Role ARN and lacks the AWS Access Key
     *   ID or the AWS Secret Access Key. Without them the AWS clients use the default credential
     *   chain of the environment, which only a self-managed deployment provides to the connector.
     */
    override fun makeWithoutExceptionHandling(
        pojo: S3DataLakeSpecification,
    ): S3DataLakeConfiguration {
        val config =
            S3DataLakeConfiguration(
                awsAccessKeyConfiguration = pojo.toAWSAccessKeyConfiguration(),
                s3BucketConfiguration = pojo.toS3BucketConfiguration(),
                icebergCatalogConfiguration = pojo.toIcebergCatalogConfiguration(),
                flushBatchSizeMb = pojo.flushBatchSizeMb,
                normalizeColumnNames = pojo.normalizeColumnNames ?: false,
            )
        if (
            featureFlags.contains(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT) &&
                config.usesDefaultCredentialChainForGlue()
        ) {
            throw ConfigErrorException(GLUE_CREDENTIALS_REQUIRED_MESSAGE)
        }
        return config
    }

    private fun S3DataLakeConfiguration.usesDefaultCredentialChainForGlue(): Boolean {
        val glue =
            icebergCatalogConfiguration.catalogConfiguration as? GlueCatalogConfiguration
                ?: return false
        return glue.awsArnRoleConfiguration.roleArn.isNullOrBlank() &&
            (awsAccessKeyConfiguration.accessKeyId.isNullOrBlank() ||
                awsAccessKeyConfiguration.secretAccessKey.isNullOrBlank())
    }
}

@Factory
class S3DataLakeConfigurationProvider(private val config: DestinationConfiguration) {
    @Singleton
    fun get(): S3DataLakeConfiguration {
        return config as S3DataLakeConfiguration
    }
}
