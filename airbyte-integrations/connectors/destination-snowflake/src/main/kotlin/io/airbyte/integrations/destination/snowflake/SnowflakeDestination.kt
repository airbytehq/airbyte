/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.snowflake

import io.airbyte.cdk.AirbyteDestinationRunner
import net.snowflake.client.internal.log.SLF4JLogger

fun main(args: Array<String>) {
    // Force the Snowflake JDBC client to use SLF4J so that we can control the output
    System.setProperty("net.snowflake.jdbc.loggerImpl", SLF4JLogger::class.java.name)

    AirbyteDestinationRunner.run(*args)
}
