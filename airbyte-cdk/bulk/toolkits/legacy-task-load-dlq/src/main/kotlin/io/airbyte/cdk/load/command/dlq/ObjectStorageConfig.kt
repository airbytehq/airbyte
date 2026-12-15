/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.load.command.dlq

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfigurationProvider
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStorageCompressionConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStorageCompressionConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStorageFormatConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStorageFormatConfigurationProvider
import io.airbyte.cdk.load.command.object_storage.ObjectStoragePathConfiguration
import io.airbyte.cdk.load.command.object_storage.ObjectStoragePathConfigurationProvider
import io.airbyte.cdk.load.command.s3.S3BucketConfiguration
import io.airbyte.cdk.load.command.s3.S3BucketConfigurationProvider
import java.io.OutputStream

interface ObjectStorageConfigProvider {
    val objectStorageConfig: ObjectStorageConfig
}

sealed interface ObjectStorageConfig {
    val type: String
}

class DisabledObjectStorageConfig : ObjectStorageConfig {
    override val type: String = "None"
}

class S3ObjectStorageConfig<T : OutputStream>(
    override val awsAccessKeyConfiguration: AWSAccessKeyConfiguration,
    override val awsArnRoleConfiguration: AWSArnRoleConfiguration,
    override val s3BucketConfiguration: S3BucketConfiguration,
    override val objectStorageCompressionConfiguration: ObjectStorageCompressionConfiguration<T>,
    override val objectStorageFormatConfiguration: ObjectStorageFormatConfiguration,
    override val objectStoragePathConfiguration: ObjectStoragePathConfiguration,
) :
    ObjectStorageConfig,
    AWSAccessKeyConfigurationProvider,
    AWSArnRoleConfigurationProvider,
    S3BucketConfigurationProvider,
    ObjectStorageCompressionConfigurationProvider<T>,
    ObjectStorageFormatConfigurationProvider,
    ObjectStoragePathConfigurationProvider {
    override val type: String = "S3"
}

fun ObjectStorageSpec?.toObjectStorageConfig(): ObjectStorageConfig =
    toObjectStorageConfig(
        isCloud =
            System.getenv(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT.envVar.name)
                ?.trim()
                ?.equals(
                    FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT.requiredEnvVarValue,
                    ignoreCase = true,
                ) == true,
    )

internal fun ObjectStorageSpec?.toObjectStorageConfig(isCloud: Boolean): ObjectStorageConfig =
    when (this) {
        null -> DisabledObjectStorageConfig()
        is DisabledObjectStorageSpec -> DisabledObjectStorageConfig()
        is S3ObjectStorageSpec -> {
            val hasKeyPair = !accessKeyId.isNullOrBlank() && !secretAccessKey.isNullOrBlank()
            if (isCloud && !hasKeyPair && roleArn.isNullOrBlank()) {
                throw ConfigErrorException(
                    "S3 object_storage_config requires AWS credentials on Airbyte Cloud. " +
                        "Set both access_key_id and secret_access_key, or set role_arn.",
                )
            }
            S3ObjectStorageConfig(
                awsAccessKeyConfiguration =
                    if (isCloud && !hasKeyPair) AWSAccessKeyConfiguration(null, null)
                    else toAWSAccessKeyConfiguration(),
                awsArnRoleConfiguration = toAWSArnRoleConfiguration(),
                s3BucketConfiguration = toS3BucketConfiguration(),
                objectStorageCompressionConfiguration = toCompressionConfiguration(),
                objectStorageFormatConfiguration = toObjectStorageFormatConfiguration(),
                objectStoragePathConfiguration =
                    ObjectStoragePathConfiguration(
                        prefix = bucketPath,
                        pathPattern = normalizePathFormat(pathFormat),
                        fileNamePattern = fileNameFormat,
                    ),
            )
        }
    }

/**
 * Normalize the path format to match how the internals of the object storage toolkit work.
 *
 * - pathPattern requires variables to be `${VAR}` (both $ and Uppercase)
 * - pathPattern doesn't guarantee it is only a path, to avoid path leaking into the filename, we
 *   add a trailing '/'.
 */
internal fun normalizePathFormat(format: String?): String? = format?.let {
    val pathWithCorrectVars =
        it.replace("""\{\w+}""".toRegex()) { match -> "${'$'}${match.value.uppercase()}" }
    if (pathWithCorrectVars.endsWith('/')) pathWithCorrectVars else "$pathWithCorrectVars/"
}
