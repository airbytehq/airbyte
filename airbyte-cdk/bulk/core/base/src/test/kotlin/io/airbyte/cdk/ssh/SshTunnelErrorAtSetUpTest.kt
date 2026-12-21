/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.AirbyteConnectorRunnable
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.Operation
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.net.ConnectException
import org.apache.sshd.common.SshException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A tunnel error that is thrown while the operation of a connector is being set up, through the
 * connector runner itself: a connector that opens its tunnel when its beans are made fails there.
 * The runner wraps what dependency injection throws, and the connector has the rules of
 * `ssh/source-classifier-rules.yml`, one of which takes "Connection refused" for the database. What
 * the connector reports is the tunnel error, with its own type and message.
 */
@Property(name = "airbyte.connector.metadata.docker-repository", value = "default_connector_name")
@Property(name = "airbyte.connector.operation", value = "read")
@Property(name = TUNNEL_DOES_NOT_OPEN, value = "true")
@MicronautTest(
    rebuildContext = true,
    propertySources = ["classpath:ssh/source-classifier-rules.yml"],
)
class SshTunnelErrorAtSetUpTest {
    @Inject lateinit var runnable: AirbyteConnectorRunnable
    @Inject lateinit var outputConsumer: BufferingOutputConsumer

    @BeforeEach
    fun setUp() {
        outputConsumer.resetNewMessagesCursor()
    }

    @Test
    fun `a sync reports the tunnel error and not the wrapper of the runner`() {
        val thrown = assertThrows(ConfigErrorException::class.java) { runnable.run() }
        assertEquals("Failed to initialize connector operation", thrown.message)
        assertTrue(generateSequence<Throwable>(thrown) { it.cause }.any { it === unreachable })
        val error: AirbyteErrorTraceMessage = outputConsumer.traces().single().error
        assertEquals(FailureType.TRANSIENT_ERROR, error.failureType)
        assertEquals(unreachable.message, error.message)
    }

    @Test
    @Property(name = "airbyte.connector.operation", value = "check")
    fun `a connection check reports the tunnel error behind its fixed beginning`() {
        runnable.run()
        val error: AirbyteErrorTraceMessage = outputConsumer.traces().single().error
        assertEquals(FailureType.CONFIG_ERROR, error.failureType)
        assertEquals(unreachable.message, error.message)
        val status: AirbyteConnectionStatus = outputConsumer.statuses().single()
        assertEquals(AirbyteConnectionStatus.Status.FAILED, status.status)
        assertEquals(
            "Could not connect with provided configuration. Error: ${unreachable.message}",
            status.message,
        )
    }

    companion object {
        /** What the tunnel code throws for a jump server that refuses the connection. */
        val unreachable: RuntimeException =
            mapSshTunnelFailure(
                SshException(
                    "DefaultConnectFuture[user@bastion.example.com/10.0.0.7:22]: Failed " +
                        "(ConnectException) to execute: Connection refused",
                    ConnectException("Connection refused"),
                ),
                SshHostKeyVerifier(SshTrustedHostMaterial.NONE, "bastion.example.com"),
                "user",
                "password",
                "bastion.example.com:22",
            )
    }
}

private const val TUNNEL_DOES_NOT_OPEN = "ssh-tunnel-error-at-set-up-test.tunnel-does-not-open"

/** The operation of a connector whose tunnel does not open when its beans are made. */
@Singleton
@Requires(property = TUNNEL_DOES_NOT_OPEN, value = "true")
class OperationWhoseTunnelDoesNotOpen : Operation {
    init {
        throw SshTunnelErrorAtSetUpTest.unreachable
    }

    override fun execute() {}
}
