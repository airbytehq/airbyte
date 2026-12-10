/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.bigquery.copy

import io.airbyte.cdk.Operation
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.fusion.FusionConfiguration
import io.airbyte.cdk.load.config.DataChannelFormat
import io.airbyte.cdk.load.orchestration.db.legacy_typing_deduping.TableCatalogByDescriptor
import io.airbyte.integrations.destination.bigquery.spec.BigqueryConfiguration
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Value
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.util.UUID

@Factory
class BigqueryFusionCopyFactory {
    @Singleton
    fun create(
        @Value("\${${Operation.PROPERTY}}") operation: String,
        bigqueryConfiguration: BigqueryConfiguration,
        names: TableCatalogByDescriptor,
        configuredCatalog: ConfiguredAirbyteCatalog,
        @Named("dataChannelFormat") dataChannelFormat: DataChannelFormat,
    ): BigqueryFusionCopy =
        createForOperation(operation) { config ->
            val runId = UUID.randomUUID()
            EnabledBigqueryFusionCopy(
                config,
                bigqueryConfiguration,
                BigqueryCopyMetadata(
                    config,
                    bigqueryConfiguration,
                    names,
                    runId,
                    dataChannelFormat,
                    configuredCatalog,
                ),
                runId,
            )
        }

    companion object {
        /** Gate on the CLI operation, since the checker internally executes a WriteOperation. */
        internal fun createForOperation(
            operation: String,
            environment: Map<String, String> = System.getenv(),
            enabledFactory: (FusionConfiguration) -> BigqueryFusionCopy,
        ): BigqueryFusionCopy {
            if (operation != "write") return DisabledBigqueryFusionCopy
            val config =
                try {
                    FusionConfiguration.fromEnvironment(environment)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                } catch (e: Exception) {
                    throw SystemErrorException(
                        "Invalid internal Fusion archive configuration: ${e.message}",
                        e,
                    )
                }
            KotlinLogging.logger {}.info { "Fusion archive copying enabled=${config != null}" }
            return config?.let(enabledFactory) ?: DisabledBigqueryFusionCopy
        }
    }
}
