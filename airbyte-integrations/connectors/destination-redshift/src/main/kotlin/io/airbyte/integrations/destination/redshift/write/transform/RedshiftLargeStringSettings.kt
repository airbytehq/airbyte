/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.write.transform

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import java.sql.SQLException
import javax.sql.DataSource

private val log = KotlinLogging.logger {}

/** Whether the target cluster allows strings up to 16,000,000 bytes inside SUPER values. */
interface LargeStringSettings {
    val enabled: Boolean
}

/**
 * Reads `is_large_string_enabled()` once and caches the result for the lifetime of the process.
 * Falls back to disabled if the query fails, e.g. on clusters without the function.
 */
@Singleton
class RedshiftLargeStringSettings(private val dataSource: DataSource) : LargeStringSettings {

    override val enabled: Boolean by lazy {
        try {
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT is_large_string_enabled()").use { rs ->
                        (rs.next() && rs.getBoolean(1)).also {
                            log.info { "Redshift large strings in SUPER enabled: $it" }
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            log.warn(e) {
                "Could not determine is_large_string_enabled(); " +
                    "assuming the $SUPER_STRING_DEFAULT_MAX_BYTES-byte limit for SUPER strings"
            }
            false
        }
    }
}
