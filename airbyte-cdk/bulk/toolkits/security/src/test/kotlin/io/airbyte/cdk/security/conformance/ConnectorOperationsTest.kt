/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import java.sql.SQLException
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
    fun `an operation other than check reports the configuration error of the connector`() {
        assertTrue(ConnectorOperations.source("discover", encrypted, cloud = true).succeeded)
        assertTrue(ConnectorOperations.source("discover", plain, cloud = false).succeeded)

        // The configuration factory of the probe connector applies the Cloud rule. The CDK
        // builds the configuration while it creates the operation, and reports what is thrown
        // there with a text of its own.
        val refused: OperationResult = ConnectorOperations.source("discover", plain, cloud = true)
        assertFalse(refused.succeeded)
        assertEquals(
            "${CloudConnectionPolicy.MESSAGE} Select one of these modes: on.",
            refused.configErrorMessage,
        )
        // What the CDK writes for the platform today: its own text, as a configuration error.
        val trace: String = refused.output.lines().first { "\"failure_type\"" in it }
        assertTrue("\"failure_type\":\"config_error\"" in trace, trace)
        assertTrue("\"message\":\"Failed to initialize connector operation\"" in trace, trace)
        // The message of the rule is in the output too, in the stack trace.
        assertTrue(refused.output.contains(CloudConnectionPolicy.MESSAGE), refused.output)
    }

    @Test
    fun `a check that fails with another error has no configuration error message`() {
        val unreachable = """{"host":"database.example.com","encrypted":true,"unreachable":true}"""
        val result: OperationResult = ConnectorOperations.source("check", unreachable, cloud = true)

        assertFalse(result.succeeded)
        // The CDK reports every failure of check to the platform as a configuration error.
        val trace: String = result.output.lines().first { "\"failure_type\"" in it }
        assertTrue("\"failure_type\":\"config_error\"" in trace, trace)
        assertTrue("the probe connector cannot reach the host" in trace, trace)
        // The connector raised no configuration error.
        assertNull(result.configErrorMessage)
    }

    @Test
    fun `the configuration error of the connector is the innermost one of the stack trace`() {
        fun trace(error: Throwable): String = ConnectorLogs.stackTrace(error)
        val rule = ConfigErrorException("Host: enter a host name.\nNot a URL.")
        val wrapped =
            ConfigErrorException(
                "Failed to initialize connector operation",
                IllegalStateException("Error instantiating bean", rule),
            )

        assertEquals(
            "Host: enter a host name.\nNot a URL.",
            ReportedStackTrace.innermostConfigErrorMessage(trace(wrapped)),
        )
        assertEquals(
            "Host: enter a host name.\nNot a URL.",
            ReportedStackTrace.innermostConfigErrorMessage(trace(rule)),
        )
        // The outer configuration error, when no cause is one.
        assertEquals(
            "Cannot use the configuration.",
            ReportedStackTrace.innermostConfigErrorMessage(
                trace(
                    ConfigErrorException(
                        "Cannot use the configuration.",
                        SQLException("refused"),
                    ),
                ),
            ),
        )
        // No configuration error in the chain; a suppressed one is not part of the chain.
        val other = IllegalStateException("refused", SQLException("no route"))
        other.addSuppressed(ConfigErrorException("suppressed"))
        assertNull(ReportedStackTrace.innermostConfigErrorMessage(trace(other)))
        assertNull(ReportedStackTrace.innermostConfigErrorMessage(""))
        assertNull(ReportedStackTrace.innermostConfigErrorMessage(null))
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

        // Other test classes log at the same time, so the line is somewhere in the text.
        assertTrue(text.contains("WARN probe from another thread\n"), text)
        assertTrue(text.contains("java.lang.IllegalArgumentException: the cause\n\tat "), text)
        assertFalse(text.contains("below the level"), text)
        assertFalse(text.contains("after the capture"), text)
    }
}
