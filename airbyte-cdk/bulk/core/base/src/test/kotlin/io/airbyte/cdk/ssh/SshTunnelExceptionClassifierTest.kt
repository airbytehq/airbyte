/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.output.ConfigError
import io.airbyte.cdk.output.ConnectorError
import io.airbyte.cdk.output.DefaultExceptionClassifier
import io.airbyte.cdk.output.ExceptionHandler
import io.airbyte.cdk.output.RegexExceptionClassifier
import io.airbyte.cdk.output.TransientError
import io.airbyte.cdk.ssh.SshTestFixture.PASSWORD
import io.airbyte.cdk.ssh.SshTestFixture.USER
import io.airbyte.cdk.ssh.SshTestFixture.await
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.open
import io.airbyte.cdk.ssh.SshTestFixture.passwordMethod
import io.airbyte.cdk.ssh.SshTestFixture.publicKeyLine
import io.airbyte.cdk.ssh.SshTestFixture.startServer
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.channels.UnresolvedAddressException
import java.sql.SQLNonTransientConnectionException
import java.time.Duration
import java.util.concurrent.TimeoutException
import org.apache.sshd.common.SshException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [SshTunnelExceptionClassifier] in the classifier chain of a connector, as dependency injection
 * builds it, with rules of three sources ordered ahead of the default classifier: see
 * `ssh/source-classifier-rules.yml`. Those rules take a "Connection refused" or a "timed out after
 * 15000 msec" anywhere among the causes for a failure of the database.
 *
 * Every error of the SSH tunnel is reported with its own type and message: thrown by an operation,
 * thrown while an operation is set up, and through a connection check. What is no tunnel error is
 * classified by the rules as before.
 */
@MicronautTest(propertySources = ["classpath:ssh/source-classifier-rules.yml"])
class SshTunnelExceptionClassifierTest {
    @Inject lateinit var handler: ExceptionHandler

    private val hostKey = key("classifier-host")
    private val bastion = "bastion.example.com:22"
    private val verifier = SshHostKeyVerifier(SshTrustedHostMaterial.NONE, "bastion.example.com")

    /** The classifiers of the connector alone: what was asked before this classifier existed. */
    private val connectorClassifiers: ExceptionHandler by lazy {
        ExceptionHandler(handler.classifiers.filterNot { it is SshTunnelExceptionClassifier })
    }

    private val databaseUnreachable =
        "Airbyte could not reach the database at the configured host and port. Check the host " +
            "and port, that MySQL accepts remote connections (bind-address, the user's host " +
            "grants), and that your firewall or security group allows Airbyte's IP addresses.\n" +
            "https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist\n" +
            "https://docs.airbyte.com/integrations/sources/mysql"

    /** What `future.verify()` of the library throws for [raised]. */
    private fun library(raised: Throwable): SshException =
        if (raised is SshException) {
            SshException(raised.disconnectCode, raised.message, raised)
        } else {
            SshException(
                "DefaultConnectFuture[$USER@bastion.example.com/10.0.0.7:22]: Failed " +
                    "(${raised.javaClass.simpleName}) to execute: ${raised.message}",
                raised,
            )
        }

    private fun classified(raised: Throwable): RuntimeException =
        mapSshTunnelFailure(library(raised), verifier, USER, "password", bastion)

    private fun thrownBy(block: () -> Unit): RuntimeException =
        assertThrows(RuntimeException::class.java) { block() }

    private fun closedPort(): Int =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    /** A tunnel that was open and whose bastion is gone: what `endpoint()` throws then. */
    private fun lostTunnel(): TransientErrorException {
        val policy =
            SshTunnelReconnectPolicy(
                initialPause = Duration.ofMillis(20),
                maxPause = Duration.ofMillis(40),
                stableAfter = Duration.ZERO,
                callerWait = Duration.ofMillis(500),
                failureCooldown = Duration.ZERO,
            )
        val registry = SshTunnelRegistry(policy = policy)
        val server = startServer(listOf(hostKey))
        try {
            val manager: SshTunnelManager =
                registry.get(
                    SshTunnelKey(
                        "db.internal",
                        5432,
                        passwordMethod(server),
                        SshConnectionOptions.DEFAULT,
                    ),
                )
            manager.endpoint()
            server.close()
            var lost: TransientErrorException? = null
            await("endpoint() says that the tunnel is lost") {
                try {
                    manager.endpoint()
                    false
                } catch (e: TransientErrorException) {
                    lost = e
                    true
                }
            }
            return lost!!
        } finally {
            registry.closeAll()
            server.close()
        }
    }

    /** Every kind of error that the tunnel code throws, by what went wrong. */
    private fun tunnelErrors(): Map<String, RuntimeException> {
        val errors = LinkedHashMap<String, RuntimeException>()
        // Failures of the connection to the jump server, the first one against a real port.
        errors["refused"] = thrownBy {
            openTunnelSession(
                SshTestFixture.remote,
                SshPasswordAuthTunnelMethod("localhost", closedPort(), USER, PASSWORD),
                SshTestFixture.options,
                SshTrustSettings.NONE,
            )
        }
        errors["refused, as the library words it"] =
            classified(ConnectException("Connection refused"))
        errors["host name that does not resolve"] = classified(UnresolvedAddressException())
        errors["reset"] = classified(SocketException("Connection reset"))
        errors["reset while writing"] = classified(SocketException("Broken pipe"))
        errors["closed during the handshake"] = classified(SshException("Session is being closed"))
        errors["lost and not re-established"] = lostTunnel()
        // Mistakes in the tunnel settings.
        errors["timeout"] =
            mapSshTunnelFailure(
                SshException(
                    "DefaultConnectFuture[$USER@bastion.example.com/10.0.0.7:22]: Failed to get " +
                        "operation result within specified timeout: 15000 msec",
                    TimeoutException("Timed out after 15000 msec"),
                ),
                verifier,
                USER,
                "password",
                bastion,
            )
        startServer(listOf(key("classifier-other-host"))).use { server ->
            errors["host key that is not trusted"] = thrownBy {
                open(server, SshTrustSettings(trustedHostKeys = publicKeyLine(hostKey)))
            }
        }
        startServer(listOf(hostKey)).use { server ->
            server.acceptPassword = false
            errors["login that is refused"] = thrownBy { open(server) }
            errors["private key that cannot be read"] = thrownBy {
                open(server, method = SshKeyAuthTunnelMethod("localhost", server.port, USER, "x"))
            }
            errors["trusted host keys that cannot be read"] = thrownBy {
                open(server, SshTrustSettings(trustedHostKeys = "not a public key"))
            }
        }
        errors["setting that is misspelled"] = thrownBy {
            ValidatedJsonUtils.parseUnvalidated(
                """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"bastion",""" +
                    """"tunnel_port":22,"tunnel_user":"user","tunnel_user_password":"pw",""" +
                    """"trusted_host_key":"ssh-ed25519 AAAA"}""",
                SshTunnelMethodConfiguration::class.java,
            )
        }
        return errors
    }

    /** What the classifiers must make of [error]: its own type, and its own message. */
    private fun own(error: Throwable): ConnectorError =
        when (error) {
            is ConfigErrorException -> ConfigError(error.message!!)
            is TransientErrorException -> TransientError(error.message!!)
            else -> throw AssertionError("Not a typed error: $error")
        }

    private fun failureType(error: Throwable): FailureType =
        if (error is ConfigErrorException) FailureType.CONFIG_ERROR else FailureType.TRANSIENT_ERROR

    /** How the connector runner wraps what a dependency injection container throws at set-up. */
    private fun atSetUp(error: Throwable): ConfigErrorException =
        ConfigErrorException(
            "Failed to initialize connector operation",
            IllegalStateException(
                "Error instantiating bean of type [Operation]\n\nMessage: ${error.message}",
                error,
            ),
        )

    @Test
    fun `the classifier of the tunnel is asked before the classifiers of the connector`() {
        assertEquals(
            listOf(
                SshTunnelExceptionClassifier::class.java,
                RegexExceptionClassifier::class.java,
                DefaultExceptionClassifier::class.java,
            ),
            handler.classifiers.map { it.javaClass },
        )
        assertEquals(listOf(Int.MIN_VALUE, 0, 1), handler.classifiers.map { it.orderValue })
        assertEquals(Int.MIN_VALUE, SSH_TUNNEL_CLASSIFIER_ORDER)
    }

    @Test
    fun `every tunnel error is reported with its own type and message`() {
        val errors: Map<String, RuntimeException> = tunnelErrors()
        assertEquals(13, errors.size)
        for ((what, error) in errors) {
            // Recognised by its type, and still the type that callers catch.
            assertInstanceOf(SshTunnelError::class.java, error, what)
            val own: ConnectorError = own(error)
            // Thrown by an operation, as it is and under exceptions of a connector.
            assertEquals(own, handler.classify(error), what)
            assertEquals(own, handler.classify(RuntimeException("Sync failed", error)), what)
            val trace: AirbyteErrorTraceMessage = handler.handle(error)
            assertEquals(failureType(error), trace.failureType, what)
            assertEquals(error.message, trace.message, what)
            // Thrown while the operation is set up: the wrapper of the runner is not the answer.
            assertEquals(own, handler.classify(atSetUp(error)), what)
            val traceAtSetUp: AirbyteErrorTraceMessage = handler.handle(atSetUp(error))
            assertEquals(failureType(error), traceAtSetUp.failureType, what)
            assertEquals(error.message, traceAtSetUp.message, what)
            // Through a connection check, which reports a config error whatever the type, with
            // the message behind its fixed beginning. The runner hands over the cause of its
            // wrapper there.
            for (checked in listOf(error, atSetUp(error).cause!!)) {
                val (checkTrace, status) = handler.handleCheckFailure(checked)
                assertEquals(FailureType.CONFIG_ERROR, checkTrace.failureType, what)
                assertEquals(error.message, checkTrace.message, what)
                assertEquals(AirbyteConnectionStatus.Status.FAILED, status.status, what)
                assertEquals(
                    "Could not connect with provided configuration. Error: ${error.message}",
                    status.message,
                    what,
                )
            }
        }
    }

    @Test
    fun `the outermost tunnel error is the answer`() {
        // A lost tunnel has the latest failed attempt among its causes, which is a tunnel error
        // as well: the message is the one about the lost tunnel.
        val lost: TransientErrorException = lostTunnel()
        val causes: List<Throwable> = generateSequence(lost.cause) { it.cause }.toList()
        assertEquals(1, causes.count { it is SshTunnelError }, causes.toString())
        assertTrue(lost.message!!.startsWith("The SSH tunnel through the bastion "), lost.message)
        assertEquals(TransientError(lost.message!!), handler.classify(lost))
        // A typed error of a connector around a tunnel error does not replace it either.
        val refused: RuntimeException = classified(ConnectException("Connection refused"))
        assertEquals(
            TransientError(refused.message!!),
            handler.classify(ConfigErrorException("The source is not available.", refused)),
        )
    }

    @Test
    fun `without the classifier the rules of the connector take tunnel errors for the database`() {
        // What this classifier is for, with the same rules and without it.
        val refused: RuntimeException = classified(ConnectException("Connection refused"))
        assertEquals(ConfigError(databaseUnreachable), connectorClassifiers.classify(refused))
        assertEquals(ConfigError(databaseUnreachable), connectorClassifiers.classify(lostTunnel()))
        val timeout: RuntimeException =
            mapSshTunnelFailure(
                SshException("Too slow", TimeoutException("Timed out after 15000 msec")),
                verifier,
                USER,
                "password",
                bastion,
            )
        assertEquals(
            TransientError("Postgres connection timeout: Database connection timeout, will retry."),
            connectorClassifiers.classify(timeout),
        )
        assertEquals(
            ConfigError("Failed to initialize connector operation"),
            connectorClassifiers.classify(atSetUp(classified(UnresolvedAddressException()))),
        )
    }

    @Test
    fun `what is no tunnel error is classified by the connector as before`() {
        val classifier = SshTunnelExceptionClassifier()
        // The database refuses the connection: no tunnel error among the causes.
        val databaseRefused =
            RuntimeException(
                SQLNonTransientConnectionException(
                    "Could not connect to address=(host=db.internal)(port=3306)(type=master)",
                    ConnectException("Connection refused"),
                ),
            )
        assertNull(classifier.classify(databaseRefused))
        assertEquals(ConfigError(databaseUnreachable), handler.classify(databaseRefused))
        assertEquals(ConfigError(databaseUnreachable), handler.classify(atSetUp(databaseRefused)))
        val (_, status) = handler.handleCheckFailure(databaseRefused)
        assertEquals(
            "Could not connect with provided configuration. Error: $databaseUnreachable",
            status.message,
        )
        // The database does not answer in time.
        val databaseTimeout = RuntimeException(TimeoutException("Timed out after 15000 msec"))
        assertNull(classifier.classify(databaseTimeout))
        assertEquals(
            TransientError("Postgres connection timeout: Database connection timeout, will retry."),
            handler.classify(databaseTimeout),
        )
        // A change data capture engine stops.
        val engineStopped =
            RuntimeException(
                "An exception occurred in the change event producer. This connector will be " +
                    "stopped.",
            )
        assertNull(classifier.classify(engineStopped))
        assertInstanceOf(ConfigError::class.java, handler.classify(engineStopped))
        // A typed error of the CDK that is no tunnel error is still refined by a rule, and one
        // that no rule matches keeps its message.
        val zeroTables = ConfigErrorException("Discovered zero tables.")
        assertNull(classifier.classify(zeroTables))
        val refined: ConnectorError = handler.classify(zeroTables)
        assertInstanceOf(ConfigError::class.java, refined)
        assertTrue(
            (refined as ConfigError).displayMessage != zeroTables.message,
            refined.toString(),
        )
        val other = TransientErrorException("The source is busy.")
        assertNull(classifier.classify(other))
        assertEquals(TransientError("The source is busy."), handler.classify(other))
        // The same words as a tunnel error, in an exception that is none.
        val sameWords = TransientErrorException(sshJumpServerUnreachableMessage(bastion))
        assertNull(classifier.classify(sameWords))
    }
}
