/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.clickhouse.write.load

import com.clickhouse.client.api.Client
import com.clickhouse.client.api.insert.InsertSettings
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ClickhouseInsertSettings(private val client: Client) {
    private val versionLookupMutex = Mutex()
    private var supportsDeduplicationToken: Boolean? = null

    private fun lookupDeduplicationTokenSupport(): Boolean {
        val version = client.queryAll("SELECT version() AS version").single().getString("version")
        val parts = version.split('.', limit = 3)
        val major = parts.first().toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()
        return major != null && minor != null && (major > 22 || (major == 22 && minor >= 2))
    }

    suspend fun forBatch(): InsertSettings {
        val useToken = versionLookupMutex.withLock {
            supportsDeduplicationToken
                ?: withContext(Dispatchers.IO) { lookupDeduplicationTokenSupport() }
                    .also { supportsDeduplicationToken = it }
        }
        val settings = InsertSettings()
        if (useToken) {
            settings.setDeduplicationToken(UUID.randomUUID().toString())
        }
        return settings
    }
}
