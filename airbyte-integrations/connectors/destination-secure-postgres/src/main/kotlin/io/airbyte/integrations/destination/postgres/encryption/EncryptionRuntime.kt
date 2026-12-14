/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.load.command.Append
import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.Overwrite
import io.airbyte.integrations.destination.postgres.config.CompiledEncryptionCatalog
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.util.UUID

/**
 * Lazy process-scoped provider. No ADC/network during construction, spec, or catalog compilation.
 */
@Singleton
class EncryptionRuntime {
    private var provider: EnvelopeProvider? = null

    @Synchronized
    private fun writer(compiled: CompiledEncryptionCatalog, profile: String): TinkFieldEncryptor {
        val current = provider ?: EnvelopeProvider.open(compiled.registry).also { provider = it }
        return current.encryptor(profile)
    }

    suspend fun encrypt(
        compiled: CompiledEncryptionCatalog,
        value: Any,
        type: LogicalType,
        context: EncryptionContext,
    ): ByteArray {
        val plan = compiled.plans.values.single { it.streamId == context.streamId }
        return writer(compiled, plan.profileId).encryptAsync(value, type, context)
    }

    suspend fun encryptedKeyset(compiled: CompiledEncryptionCatalog, profileId: String): ByteArray =
        kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
            writer(compiled, profileId).encryptedKeyset
        }

    suspend fun preflight(compiled: CompiledEncryptionCatalog) {
        validateSupported(compiled)
        for (plan in compiled.plans.values.distinctBy { it.profileId }) {
            writer(compiled, plan.profileId)
                .encryptAsync(
                    "secure-postgres-preflight",
                    LogicalType.STRING,
                    EncryptionContext(
                        plan.datasetId,
                        plan.streamId,
                        "preflight-v1",
                        UUID.randomUUID().toString(),
                    ),
                )
        }
    }

    @PreDestroy
    @Synchronized
    fun close() {
        provider?.close()
        provider = null
    }

    companion object {
        fun validateSupported(compiled: CompiledEncryptionCatalog) {
            requireConfig(
                !compiled.rawTablesOnly || compiled.catalog.streams.none { it.tableSchema.importType is Dedupe },
                "Encrypted dedup requires typed tables; legacy raw mode does not support dedup",
            )
            requireConfig(
                compiled.catalog.streams.all {
                    when (it.tableSchema.importType) {
                        // Platform normalizes full refresh/overwrite into Append plus generation IDs.
                        Append -> it.minimumGenerationId == 0L || it.minimumGenerationId == it.generationId
                        Overwrite -> it.minimumGenerationId == it.generationId
                        is Dedupe -> it.minimumGenerationId == 0L || it.minimumGenerationId == it.generationId
                        else -> false
                    }
                },
                "Encrypted writes support Append, Dedup and full-generation Overwrite; hybrid refresh is unsupported",
            )
            requireConfig(
                compiled.catalog.streams.all {
                    val mode = it.tableSchema.importType
                    mode !is Dedupe || (mode.primaryKey.isNotEmpty() && mode.primaryKey.all { key -> key.isNotEmpty() })
                },
                "Encrypted dedup requires a nonempty primary key",
            )
            requireConfig(
                compiled.catalog.streams.all { stream ->
                    val mode = stream.tableSchema.importType
                    mode !is Dedupe || (
                        mode.primaryKey.all { key -> key.size == 1 } &&
                        mode.cursor.size <= 1 &&
                        (mode.primaryKey.flatten() + mode.cursor).all { it in stream.tableSchema.columnSchema.inputSchema }
                    )
                },
                "Encrypted dedup requires primary keys and cursor to reference existing top-level columns",
            )
            requireConfig(
                compiled.plans.values.all { plan ->
                    plan.fields.all {
                        (it.path.segments.size == 1) == (it.storage == StorageEncoding.BYTEA)
                    }
                },
                "Whole columns require bytea; nested paths require jsonb_node",
            )
            requireConfig(
                compiled.catalog.streams.all { stream ->
                    stream.tableSchema.columnSchema.inputSchema.keys.none {
                        it.startsWith("_ab_cdc_")
                    }
                },
                "Encrypted CDC is unsupported",
            )
        }
    }
}
