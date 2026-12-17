/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * [ConnectorOperations] with the command line entry point of the CDK and the probe connector of
 * these tests: how an operation that succeeds, one that ends with a configuration error and one
 * that ends with another error are reported, with and without the feature flag of Airbyte Cloud.
 */
@Timeout(120)
class ConnectorOperationsTest {
    private val encrypted = """{"host":"database.example.com","encrypted":true}"""
    private val plain = """{"host":"database.example.com","encrypted":false,"other":"a b"}"""

    @Test
    fun `an operation that succeeds`() {
        for (cloud in listOf(false, true)) {
            val result: OperationResult = ConnectorOperations.source("check", encrypted, cloud)

            assertTrue(result.succeeded, result.output)
            assertNull(result.configErrorMessage)
            assertTrue(
                result.output.contains(
                    """{"type":"CONNECTION_STATUS","connectionStatus":{"status":"SUCCEEDED"}}""",
                ),
                result.output,
            )
            // The log lines of the operation are part of the output.
            assertTrue(
                result.output.contains("Checking the host database.example.com."),
                result.output,
            )
        }
    }

    @Test
    fun `the feature flag of Airbyte Cloud reaches the connector`() {
        assertTrue(ConnectorOperations.source("check", plain, cloud = false).succeeded)

        val refused: OperationResult = ConnectorOperations.source("check", plain, cloud = true)
        assertFalse(refused.succeeded)
        assertEquals(
            "${CloudConnectionPolicy.MESSAGE} Select one of these modes: on.",
            refused.configErrorMessage,
        )
        assertTrue(refused.output.contains(""""failure_type":"config_error""""), refused.output)
        assertTrue(refused.output.contains(""""status":"FAILED""""), refused.output)
    }

    @Test
    fun `a destination runs the same way`() {
        assertTrue(ConnectorOperations.destination("check", encrypted, cloud = true).succeeded)

        val refused: OperationResult = ConnectorOperations.destination("check", plain, cloud = true)
        assertFalse(refused.succeeded)
        assertTrue(refused.configErrorMessage.orEmpty().startsWith(CloudConnectionPolicy.MESSAGE))
    }

    @Test
    fun `an operation that ends with another error`() {
        val result: OperationResult =
            ConnectorOperations.destination("write", encrypted, cloud = false)

        assertFalse(result.succeeded)
        assertNull(result.configErrorMessage)
        assertTrue(result.output.contains(""""failure_type":"system_error""""), result.output)
        assertTrue(
            result.output.contains("IllegalStateException: the probe connector cannot write"),
            result.output,
        )
    }

    @Test
    fun `the log lines of other threads are collected, with the stack trace of an exception`() {
        val log = io.github.oshai.kotlinlogging.KotlinLogging.logger("probe")
        val text: String = ConnectorLogs.capture {
            val thread = Thread {
                log.warn(IllegalArgumentException("the cause")) { "from another thread" }
            }
            thread.start()
            thread.join()
            log.debug { "below the level of the logging configuration" }
        }
        log.info { "after the capture" }

        assertTrue(text.startsWith("WARN probe from another thread\n"), text)
        assertTrue(text.contains("java.lang.IllegalArgumentException: the cause\n\tat "), text)
        assertFalse(text.contains("below the level"), text)
        assertFalse(text.contains("after the capture"), text)
    }
}
