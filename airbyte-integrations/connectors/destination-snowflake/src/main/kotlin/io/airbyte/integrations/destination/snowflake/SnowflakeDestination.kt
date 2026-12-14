/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.snowflake

import io.airbyte.cdk.AirbyteDestinationRunner

internal const val SNOWFLAKE_JDBC_LOGGER_IMPL_PROPERTY = "net.snowflake.jdbc.loggerImpl"

// Snowflake JDBC 4.x moved SLF4JLogger to an internal package, but it still only selects SLF4J
// when given this legacy 3.x class name.
internal const val SNOWFLAKE_JDBC_SLF4J_LOGGER_IMPL = "net.snowflake.client.log.SLF4JLogger"

fun main(args: Array<String>) {
    // Force the Snowflake JDBC client to use SLF4J so that we can control the output
    System.setProperty(SNOWFLAKE_JDBC_LOGGER_IMPL_PROPERTY, SNOWFLAKE_JDBC_SLF4J_LOGGER_IMPL)

    AirbyteDestinationRunner.run(*args)
}
