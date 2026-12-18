/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery

import com.google.auth.Credentials
import com.google.auth.oauth2.GoogleCredentials
import com.google.cloud.bigquery.BigQuery
import com.google.cloud.bigquery.BigQueryOptions
import com.google.cloud.storage.StorageOptions
import io.airbyte.cdk.load.check.DestinationCheckerSync
import io.airbyte.cdk.load.command.DestinationCatalog
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.file.gcs.GcsClient
import io.airbyte.cdk.load.file.gcs.GcsClientFactory
import io.airbyte.cdk.load.orchestration.db.DefaultTempTableNameGenerator
import io.airbyte.cdk.load.orchestration.db.direct_load_table.DefaultDirectLoadTableSqlOperations
import io.airbyte.cdk.load.orchestration.db.direct_load_table.DirectLoadTableExecutionConfig
import io.airbyte.cdk.load.orchestration.db.direct_load_table.DirectLoadTableWriter
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.NoopTypingDedupingSqlGenerator
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.TableCatalog
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.TypingDedupingExecutionConfig
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.TypingDedupingFinalTableOperations
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.TypingDedupingWriter
import io.airbyte.cdk.load.state.SyncManager
import io.airbyte.cdk.load.task.DestinationTaskLauncher
import io.airbyte.cdk.load.write.DestinationWriter
import io.airbyte.cdk.load.write.StreamStateStore
import io.airbyte.cdk.load.write.WriteOperation
import io.airbyte.integrations.destination.bigquery.check.BigqueryCheckCleaner
import io.airbyte.integrations.destination.bigquery.copy.BigqueryCopyWriter
import io.airbyte.integrations.destination.bigquery.copy.BigqueryFusionCopy
import io.airbyte.integrations.destination.bigquery.spec.BigqueryConfiguration
import io.airbyte.integrations.destination.bigquery.spec.GcsStagingConfiguration
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigQueryBulkOneShotUploader
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigQueryBulkOneShotUploaderStep
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryAdcGcsClient
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryBulkLoadConfiguration
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryConfiguredForAdcGcs
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryConfiguredForBulkLoad
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryConfiguredForHmacGcs
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryHmacGcsConfiguration
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.BigQueryDatabaseHandler
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.direct_load_tables.BigqueryDirectLoadDatabaseInitialStatusGatherer
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.direct_load_tables.BigqueryDirectLoadNativeTableOperations
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.direct_load_tables.BigqueryDirectLoadSqlGenerator
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.direct_load_tables.BigqueryDirectLoadSqlTableOperations
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.legacy_raw_tables.BigqueryRawTableOperations
import io.airbyte.integrations.destination.bigquery.write.typing_deduping.legacy_raw_tables.BigqueryTypingDedupingDatabaseInitialStatusGatherer
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.io.InputStream
import java.io.OutputStream

private val logger = KotlinLogging.logger {}

internal fun bigqueryOptionsBuilder(
    projectId: String,
    credentials: Credentials,
): BigQueryOptions.Builder =
    BigQueryOptions.newBuilder()
        .setProjectId(projectId)
        .setCredentials(credentials)
        .setHeaderProvider(BigQueryUtils.headerProvider)
        .setRetrySettings(BigQueryRetryPolicy.retrySettings)
        .setResultRetryAlgorithm(BigQueryRetryPolicy.resultRetryAlgorithm)

@Factory
class BigqueryBeansFactory {
    @Singleton fun getConfig(config: DestinationConfiguration) = config as BigqueryConfiguration

    @Singleton
    @Requires(condition = BigqueryConfiguredForBulkLoad::class)
    fun getBulkLoadConfig(config: BigqueryConfiguration) = BigqueryBulkLoadConfiguration(config)

    @Singleton
    @Requires(condition = BigqueryConfiguredForHmacGcs::class)
    fun getHmacGcsConfig(config: BigqueryConfiguration) =
        BigqueryHmacGcsConfiguration(
            (config.loadingMethod as GcsStagingConfiguration).gcsClientConfig,
        )

    @Singleton
    @Primary
    @Replaces(value = GcsClient::class, factory = GcsClientFactory::class)
    @Requires(condition = BigqueryConfiguredForAdcGcs::class)
    @Bean(preDestroy = "close")
    fun getAdcGcsClient(config: BigqueryConfiguration): BigqueryAdcGcsClient {
        val staging = config.loadingMethod as GcsStagingConfiguration
        val storage =
            StorageOptions.newBuilder()
                .setProjectId(config.projectId)
                .setCredentials(GoogleCredentials.getApplicationDefault())
                .build()
                .service
        return BigqueryAdcGcsClient(storage, staging.gcsClientConfig)
    }

    @Singleton
    @Named("bigQueryOneShotStep")
    @Requires(condition = BigqueryConfiguredForBulkLoad::class)
    @Requires(property = "airbyte.destination.core.data-channel.medium", value = "SOCKET")
    fun <O : OutputStream> getBigQueryOneShotStep(
        bigQueryOneShotUploader: BigQueryBulkOneShotUploader<O>,
        taskFactory: io.airbyte.cdk.load.task.internal.LoadPipelineStepTaskFactory,
        @Named("numInputPartitions") numInputPartitions: Int,
    ): BigQueryBulkOneShotUploaderStep<io.airbyte.cdk.load.message.StreamKey, O> {
        return BigQueryBulkOneShotUploaderStep(
            bigQueryOneShotUploader,
            taskFactory,
            numInputPartitions,
        )
    }

    @Singleton
    @Named("checkNamespace")
    fun getCheckNamespace(config: BigqueryConfiguration): String = config.datasetId

    @Singleton
    fun getChecker(
        catalog: DestinationCatalog,
        @Named("inputStream") stdinPipe: InputStream,
        taskLauncher: DestinationTaskLauncher,
        syncManager: SyncManager,
    ) =
        DestinationCheckerSync(
            catalog,
            stdinPipe,
            WriteOperation(taskLauncher, syncManager),
            BigqueryCheckCleaner(),
        )

    @Singleton
    fun getWriter(
        bigquery: BigQuery,
        @Named("jobProjectBigquery") jobProjectBigquery: BigQuery,
        config: BigqueryConfiguration,
        names: TableCatalog,
        // micronaut will only instantiate a single instance of StreamStateStore,
        // so accept it as a * generic and cast as needed.
        // we use a different type depending on whether we're in legacy raw tables vs
        // direct-load tables mode.
        streamStateStore: StreamStateStore<*>,
        catalog: DestinationCatalog,
        archive: BigqueryFusionCopy,
        syncManager: SyncManager,
    ): DestinationWriter {
        val destinationHandler =
            BigQueryDatabaseHandler(
                bigquery,
                jobProjectBigquery,
                config.datasetLocation.region,
                config.jobProjectId,
            )
        if (config.legacyRawTablesOnly) {
            // force smart cast
            @Suppress("UNCHECKED_CAST")
            streamStateStore as StreamStateStore<TypingDedupingExecutionConfig>
            return BigqueryCopyWriter(
                TypingDedupingWriter(
                    names,
                    BigqueryTypingDedupingDatabaseInitialStatusGatherer(bigquery),
                    destinationHandler,
                    BigqueryRawTableOperations(bigquery),
                    TypingDedupingFinalTableOperations(
                        NoopTypingDedupingSqlGenerator,
                        destinationHandler,
                    ),
                    disableTypeDedupe = true,
                    streamStateStore = streamStateStore,
                ),
                catalog,
                archive,
                syncManager,
            )
        } else {
            val sqlTableOperations =
                BigqueryDirectLoadSqlTableOperations(
                    DefaultDirectLoadTableSqlOperations(
                        BigqueryDirectLoadSqlGenerator(
                            projectId = config.projectId,
                            cdcDeletionMode = config.cdcDeletionMode,
                        ),
                        destinationHandler,
                    ),
                    bigquery,
                    config.jobProjectId,
                    config.datasetLocation.region,
                )
            // force smart cast
            @Suppress("UNCHECKED_CAST")
            streamStateStore as StreamStateStore<DirectLoadTableExecutionConfig>
            val tempTableNameGenerator =
                DefaultTempTableNameGenerator(internalNamespace = config.internalTableDataset)

            return BigqueryCopyWriter(
                DirectLoadTableWriter(
                    internalNamespace = config.internalTableDataset,
                    names = names,
                    stateGatherer =
                        BigqueryDirectLoadDatabaseInitialStatusGatherer(
                            bigquery,
                            tempTableNameGenerator,
                        ),
                    destinationHandler = destinationHandler,
                    nativeTableOperations =
                        BigqueryDirectLoadNativeTableOperations(
                            bigquery,
                            sqlTableOperations,
                            destinationHandler,
                            projectId = config.projectId,
                            tempTableNameGenerator,
                        ),
                    sqlTableOperations = sqlTableOperations,
                    streamStateStore = streamStateStore,
                    tempTableNameGenerator,
                ),
                catalog,
                archive,
                syncManager,
            )
        }
    }

    @Singleton
    @Primary
    fun getBigqueryClient(config: BigqueryConfiguration): BigQuery {
        // Follows this order of resolution:
        // https://cloud.google.com/java/docs/reference/google-auth-library/latest/com.google.auth.oauth2.GoogleCredentials#com_google_auth_oauth2_GoogleCredentials_getApplicationDefault
        val credentials =
            if (config.credentialsJson == null) {
                logger.info { "Using the default service account credential from environment." }
                GoogleCredentials.getApplicationDefault()
            } else {
                // The JSON credential can either be a raw JSON object, or a serialized JSON object.
                serviceAccountCredentials(config.credentialsJson)
            }
        return bigqueryOptionsBuilder(config.projectId, credentials).build().service
    }

    @Singleton
    @Named("jobProjectBigquery")
    fun getJobProjectBigqueryClient(config: BigqueryConfiguration, bigquery: BigQuery): BigQuery =
        if (config.jobProjectId == config.projectId) {
            bigquery
        } else {
            bigquery.options
                .toBuilder()
                .setProjectId(config.jobProjectId)
                .setHeaderProvider(BigQueryUtils.headerProvider)
                .setRetrySettings(BigQueryRetryPolicy.retrySettings)
                .setResultRetryAlgorithm(BigQueryRetryPolicy.resultRetryAlgorithm)
                .build()
                .service
        }
}
