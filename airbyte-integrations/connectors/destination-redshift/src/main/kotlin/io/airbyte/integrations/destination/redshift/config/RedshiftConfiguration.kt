/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.config

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import jakarta.inject.Singleton

/** Typed configuration for Redshift destination. */
data class RedshiftConfiguration(
    val host: String,
    val port: Int,
    val database: String,
    val schema: String,
    val username: String,
    val password: String,
    val jdbcUrlParams: String?,
    val uploadingMethod: S3StagingConfiguration?,
    val tunnelMethod: SshTunnelMethodConfiguration?,
    val dropCascade: Boolean,
) : DestinationConfiguration()

internal const val CLOUD_S3_ACCESS_KEY_REQUIRED_MESSAGE =
    "On Airbyte Cloud, S3 staging requires an S3 Access Key Id and an S3 Secret Access Key."

internal const val INCOMPLETE_S3_ACCESS_KEY_MESSAGE =
    "Enter both the S3 Access Key Id and the S3 Secret Access Key, or leave both empty."

/** Factory for creating RedshiftConfiguration from RedshiftSpecification. */
@Singleton
class RedshiftConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<RedshiftSpecification, RedshiftConfiguration> {

    /**
     * Builds the configuration from the connector config.
     *
     * - Rejects an S3 access key pair with only one of its two keys.
     * - On Airbyte Cloud, rejects S3 staging without a key pair. Without one, the S3 client uses
     *   the AWS default credential chain of the environment, which only a self-managed deployment
     *   provides to the connector.
     */
    override fun makeWithoutExceptionHandling(pojo: RedshiftSpecification): RedshiftConfiguration {
        pojo.uploadingMethod?.let { validateAccessKeyPair(it) }
        return RedshiftConfiguration(
            host = pojo.host,
            port = pojo.port,
            database = pojo.database,
            schema = pojo.schema,
            username = pojo.username,
            password = pojo.password,
            jdbcUrlParams = pojo.jdbcUrlParams,
            uploadingMethod = pojo.uploadingMethod,
            tunnelMethod = pojo.getTunnelMethodValue(),
            dropCascade = pojo.dropCascade ?: false,
        )
    }

    private fun validateAccessKeyPair(staging: S3StagingConfiguration) {
        val hasAccessKeyId = !staging.accessKeyId.isNullOrBlank()
        val hasSecretAccessKey = !staging.secretAccessKey.isNullOrBlank()
        if (
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags &&
                !(hasAccessKeyId && hasSecretAccessKey)
        ) {
            throw ConfigErrorException(CLOUD_S3_ACCESS_KEY_REQUIRED_MESSAGE)
        }
        if (hasAccessKeyId != hasSecretAccessKey) {
            throw ConfigErrorException(INCOMPLETE_S3_ACCESS_KEY_MESSAGE)
        }
    }
}
