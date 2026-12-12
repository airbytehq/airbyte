/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.clickhouse.write.load

import com.clickhouse.client.api.Client
import com.clickhouse.client.api.ClientConfigProperties
import com.clickhouse.client.api.insert.InsertSettings
import java.util.UUID

internal class ClickhouseInsertSettings(client: Client) {
    private val supportsDeduplicationToken by lazy {
        val version = client.queryAll("SELECT version() AS version").single().getString("version")
        val parts = version.split('.', limit = 3)
        val major = parts.first().toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()
        major != null && minor != null && (major > 22 || (major == 22 && minor >= 2))
    }

    fun forBatch(): InsertSettings {
        val settings = InsertSettings().setOption(ClientConfigProperties.RETRY_ON_FAILURE.key, 0)
        if (supportsDeduplicationToken) {
            settings.setDeduplicationToken(UUID.randomUUID().toString())
        }
        return settings
    }
}
