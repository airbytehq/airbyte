/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.clickhouse.write.load

import com.clickhouse.client.api.Client
import com.clickhouse.client.api.insert.InsertSettings
import io.airbyte.cdk.load.schema.model.TableName
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ClickhouseInsertSettings(private val client: Client) {
    data class Batch(val settings: InsertSettings, val canRetryInsert: Boolean)

    private data class TablePolicy(val useToken: Boolean, val noRetryReason: String?)

    private val log = KotlinLogging.logger {}
    private val lookupMutex = Mutex()
    private var supportsDeduplicationToken: Boolean? = null
    private val tablePolicies = mutableMapOf<TableName, TablePolicy>()

    private fun lookupDeduplicationTokenSupport(): Boolean {
        val version = client.queryAll("SELECT version() AS version").single().getString("version")
        val parts = version.split('.', limit = 3)
        val major = parts.first().toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()
        return major != null && minor != null && (major > 22 || (major == 22 && minor >= 2))
    }

    suspend fun forBatch(tableName: TableName): Batch {
        val policy = lookupMutex.withLock {
            tablePolicies.getOrPut(tableName) {
                withContext(Dispatchers.IO) { lookupTablePolicy(tableName) }
                    .also { policy ->
                        policy.noRetryReason?.let { reason ->
                            log.info {
                                "ClickHouse connector insert retries disabled for " +
                                    "${tableName.namespace}.${tableName.name}: $reason"
                            }
                        }
                    }
            }
        }
        val settings = InsertSettings()
        if (policy.useToken) {
            settings.setDeduplicationToken(UUID.randomUUID().toString())
        }
        return Batch(settings, canRetryInsert = policy.noRetryReason == null)
    }

    private fun lookupTablePolicy(tableName: TableName): TablePolicy {
        val useToken =
            supportsDeduplicationToken
                ?: lookupDeduplicationTokenSupport().also { supportsDeduplicationToken = it }
        if (!useToken) return TablePolicy(false, "the server does not support insert tokens")

        val table =
            client
                .queryAll(
                    TABLE_QUERY,
                    mapOf("database" to tableName.namespace, "name" to tableName.name),
                )
                .single()
        val engine = table.getString("engine")
        if (!engine.endsWith("MergeTree"))
            return TablePolicy(true, "$engine is not a MergeTree engine")
        if (table.getInteger("async_insert") != 0)
            return TablePolicy(true, "async_insert is enabled")
        if (table.getInteger("deduplicate") != 1) {
            return TablePolicy(true, "insert deduplication is disabled")
        }

        val replicated = engine.startsWith("Replicated")
        val windowName =
            if (replicated || engine.startsWith("Shared")) {
                "replicated_deduplication_window"
            } else {
                "non_replicated_deduplication_window"
            }
        val window =
            tableSetting(table.getString("engine_full"), windowName)
                ?: client
                    .queryAll(
                        if (replicated) REPLICATED_WINDOW_QUERY else WINDOW_QUERY,
                        mapOf("name" to windowName),
                    )
                    .singleOrNull()
                    ?.getString("value")
        return TablePolicy(
            true,
            if (window?.removeSurrounding("'")?.toULongOrNull()?.let { it > 0u } == true) null
            else "$windowName is not positive",
        )
    }

    private fun tableSetting(engineFull: String, name: String): String? {
        var depth = 0
        val tokens =
            SQL_TOKEN.findAll(engineFull)
                .mapNotNull { match ->
                    when (val token = match.value) {
                        "(",
                        "[",
                        "{" -> {
                            depth++
                            null
                        }
                        ")",
                        "]",
                        "}" -> {
                            depth--
                            null
                        }
                        else -> token.takeIf { depth == 0 }
                    }
                }
                .toList()
        val settings =
            tokens.indices.firstOrNull { i ->
                tokens[i].equals("SETTINGS", ignoreCase = true) && tokens.getOrNull(i + 2) == "="
            } ?: return null
        val index =
            (settings + 1 until tokens.size).lastOrNull { i ->
                (i == settings + 1 || tokens[i - 1] == ",") &&
                    tokens[i].trim('`', '"') == name &&
                    tokens.getOrNull(i + 1) == "="
            } ?: return null
        val afterValue = tokens.getOrNull(index + 3)
        return if (afterValue == null || afterValue == ",") tokens.getOrElse(index + 2) { "" }
        else ""
    }

    companion object {
        internal const val TABLE_QUERY =
            "SELECT engine, engine_full, toUInt8(getSetting('async_insert')) AS async_insert, " +
                "(SELECT toUInt8(multiIf(mode = 'enable', 1, " +
                "mode IN ('', 'backward_compatible_choice'), toUInt8(getSetting('insert_deduplicate')), 0)) " +
                "FROM (SELECT maxIf(value, name = 'deduplicate_insert') AS mode FROM system.settings)) AS deduplicate " +
                "FROM system.tables WHERE database = {database:String} AND name = {name:String}"
        internal const val WINDOW_QUERY =
            "SELECT value FROM system.merge_tree_settings WHERE name = {name:String}"
        internal const val REPLICATED_WINDOW_QUERY =
            "SELECT value FROM system.replicated_merge_tree_settings WHERE name = {name:String}"

        private val SQL_TOKEN =
            Regex(
                """'(?:\\.|''|[^'\\])*'|`(?:\\.|``|[^`\\])*`|"(?:\\.|""|[^"\\])*"|[\p{L}_][\p{L}\p{N}_]*|[0-9]+|[^\s]""",
            )
    }
}
