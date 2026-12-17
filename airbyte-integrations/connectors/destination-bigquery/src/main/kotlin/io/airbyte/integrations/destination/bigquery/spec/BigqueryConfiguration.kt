/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.load.command.gcs.GcsClientConfiguration
import io.airbyte.cdk.load.command.gcs.GcsHmacKeyConfiguration
import io.airbyte.cdk.load.write.db.DbConstants
import jakarta.inject.Singleton

data class BigqueryConfiguration(
    val projectId: String,
    val jobProjectId: String,
    val datasetLocation: BigqueryRegion,
    val datasetId: String,
    val loadingMethod: LoadingMethodConfiguration,
    val credentialsJson: String?,
    val cdcDeletionMode: CdcDeletionMode,
    val internalTableDataset: String,
    val legacyRawTablesOnly: Boolean,
) : DestinationConfiguration() {
    override val numOpenStreamWorkers = 3
    // currently the base cdk declares 0.2 as the default.
    // use 0.4 so that we support 20MiB records.
    override val maxMessageQueueMemoryUsageRatio = 0.4
}

sealed interface LoadingMethodConfiguration

data object BatchedStandardInsertConfiguration : LoadingMethodConfiguration

data class GcsStagingConfiguration(
    val gcsClientConfig: GcsClientConfiguration,
    val filePostProcessing: GcsFilePostProcessing,
    val useApplicationDefaultCredentials: Boolean = false,
) : LoadingMethodConfiguration

internal const val SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE =
    "The Service Account Key JSON is required on Airbyte-hosted data planes. " +
        "Keyless authentication is only available on self-managed or Flex data planes."

@Singleton
class BigqueryConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<BigquerySpecification, BigqueryConfiguration> {

    constructor() : this(emptySet())

    override fun makeWithoutExceptionHandling(pojo: BigquerySpecification): BigqueryConfiguration {
        val isAirbyteHosted = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
        val credentialsJson =
            when (val authentication = pojo.authentication) {
                is BigqueryServiceAccountKeySpecification -> authentication.credentialsJson
                is BigqueryAdcSpecification -> null
                null -> pojo.credentialsJson
            }?.takeUnless(String::isBlank)
        if (isAirbyteHosted && credentialsJson == null) {
            throw ConfigErrorException(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE)
        }
        if (
            pojo.authentication is BigqueryServiceAccountKeySpecification && credentialsJson == null
        ) {
            throw ConfigErrorException(
                "Enter the Service Account Key JSON or select Default Google Credentials.",
            )
        }
        val loadingMethodConfig =
            when (val loadingMethod = pojo.loadingMethod) {
                is GcsStagingSpecification -> {
                    val credential = loadingMethod.credential
                    if (credential is BigqueryGcsAdcSpecification && isAirbyteHosted) {
                        throw ConfigErrorException(
                            "Select HMAC Key for GCS staging on Airbyte-hosted data planes. Keyless authentication is only available on self-managed or Flex data planes.",
                        )
                    }
                    GcsStagingConfiguration(
                        GcsClientConfiguration(
                            loadingMethod.gcsBucketName,
                            loadingMethod.path,
                            when (credential) {
                                is BigqueryGcsHmacSpecification ->
                                    GcsHmacKeyConfiguration(
                                        credential.accessKeyId,
                                        credential.secretAccessKey,
                                    )
                                // The CDK's GcsBlob requires a config even for the native client.
                                is BigqueryGcsAdcSpecification -> GcsHmacKeyConfiguration("", "")
                            },
                            pojo.datasetLocation.gcsRegion.region,
                        ),
                        loadingMethod.filePostProcessing ?: GcsFilePostProcessing.DELETE,
                        useApplicationDefaultCredentials =
                            credential is BigqueryGcsAdcSpecification,
                    )
                }
                is BatchedStandardInsertSpecification,
                null -> BatchedStandardInsertConfiguration
            }
        return BigqueryConfiguration(
            projectId = pojo.projectId,
            jobProjectId = pojo.jobProjectId?.takeUnless(String::isBlank) ?: pojo.projectId,
            pojo.datasetLocation,
            datasetId = pojo.datasetId,
            loadingMethodConfig,
            credentialsJson = credentialsJson,
            // default to hard delete for backwards compatibility.
            cdcDeletionMode = pojo.cdcDeletionMode ?: CdcDeletionMode.HARD_DELETE,
            internalTableDataset =
                pojo.internalTableDataset?.takeUnless(String::isBlank)
                    ?: DbConstants.DEFAULT_RAW_TABLE_NAMESPACE,
            legacyRawTablesOnly = pojo.legacyRawTablesOnly ?: false,
        )
    }
}
