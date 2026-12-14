/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake

import net.snowflake.client.internal.log.SFLoggerFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated

@Isolated
internal class SnowflakeDestinationTest {

    @Test
    fun testSnowflakeJdbcLogsThroughSlf4j() {
        val previousProperty =
            System.setProperty(
                SNOWFLAKE_JDBC_LOGGER_IMPL_PROPERTY,
                SNOWFLAKE_JDBC_SLF4J_LOGGER_IMPL,
            )
        // The driver caches its logger choice on first use, possibly by an earlier test in
        // this JVM, so clear it to make the driver read the property.
        val cachedLoggerImpl =
            SFLoggerFactory::class.java.getDeclaredField("loggerImplementation").apply {
                isAccessible = true
            }
        val previousLoggerImpl = cachedLoggerImpl.get(null)
        try {
            cachedLoggerImpl.set(null, null)

            assertEquals("SLF4J", SFLoggerFactory.getLoggerImplementationName())
        } finally {
            cachedLoggerImpl.set(null, previousLoggerImpl)
            if (previousProperty == null) {
                System.clearProperty(SNOWFLAKE_JDBC_LOGGER_IMPL_PROPERTY)
            } else {
                System.setProperty(SNOWFLAKE_JDBC_LOGGER_IMPL_PROPERTY, previousProperty)
            }
        }
    }
}
