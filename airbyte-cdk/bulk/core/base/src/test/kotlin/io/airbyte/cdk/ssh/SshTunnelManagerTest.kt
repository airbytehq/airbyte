/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.SshTunnelConfiguration
import io.airbyte.cdk.ssh.SshTestFixture.EchoServer
import io.airbyte.cdk.ssh.SshTestFixture.LogCapture
import io.airbyte.cdk.ssh.SshTestFixture.Network
import io.airbyte.cdk.ssh.SshTestFixture.PASSWORD
import io.airbyte.cdk.ssh.SshTestFixture.PrivateKeys
import io.airbyte.cdk.ssh.SshTestFixture.Server
import io.airbyte.cdk.ssh.SshTestFixture.USER
import io.airbyte.cdk.ssh.SshTestFixture.await
import io.airbyte.cdk.ssh.SshTestFixture.fingerprint
import io.airbyte.cdk.ssh.SshTestFixture.isFree
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.keyMethod
import io.airbyte.cdk.ssh.SshTestFixture.liveThreads
import io.airbyte.cdk.ssh.SshTestFixture.passwordMethod
import io.airbyte.cdk.ssh.SshTestFixture.publicKeyLine
import io.airbyte.cdk.ssh.SshTestFixture.roundTrip
import io.airbyte.cdk.ssh.SshTestFixture.sshThreadsSince
import io.airbyte.cdk.ssh.SshTestFixture.startServer
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPair
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.SshException
import org.apache.sshd.common.channel.Channel
import org.apache.sshd.common.channel.ChannelListener
import org.apache.sshd.common.forward.ChannelToPortHandler
import org.apache.sshd.common.forward.TcpipClientChannel
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.mina.MinaSession
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated

/**
 * [SshTunnelManager] against an in-process bastion: sharing, closing, failed opens, reconnects on
 * the same local port, and the shutdown hook.
 *
 * Isolated because it asserts on what is true of the whole JVM: which SSH client threads are alive
 * and which loopback ports are bound. Nothing here sleeps for a fixed time; what happens on other
 * threads is awaited with a deadline, see [SshTestFixture.await].
 */
@Isolated
class SshTunnelManagerTest {
    private val host: KeyPair = key("manager-host")
    private val otherHost: KeyPair = key("manager-other-host")

    /** Every SSH client that a manager of [registry] started, in order. */
    private val clients = CopyOnWriteArrayList<SshClient>()

    /**
     * Short pauses, a short wait for callers, no cool-down, and no connection counts as
     * short-lived. The attempt timeout stays long: a slow machine must not fail an attempt.
     */
    private val quickPolicy =
        SshTunnelReconnectPolicy(
            initialPause = Duration.ofMillis(20),
            maxPause = Duration.ofMillis(40),
            stableAfter = Duration.ZERO,
            callerWait = Duration.ofSeconds(2),
            failureCooldown = Duration.ZERO,
        )
    private val registry = SshTunnelRegistry(policy = quickPolicy) { clients.add(it) }
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    @AfterEach
    fun closeTunnels() {
        registry.closeAll()
        executor.shutdownNow()
    }

    private fun tunnelKey(
        server: Server,
        remote: SshdSocketAddress = SshTestFixture.remote,
        method: SshTunnelMethodConfiguration = passwordMethod(server),
        options: SshConnectionOptions = SshConnectionOptions.DEFAULT,
    ) = SshTunnelKey(remote.hostName, remote.port, method, options)

    private fun trusting(server: Server, hostKey: KeyPair): SshPasswordAuthTunnelMethod =
        passwordMethod(server).copy(trustedHostKeys = publicKeyLine(hostKey))

    /** The password method for a bastion that is reached through [network]. */
    private fun through(network: Network) =
        SshPasswordAuthTunnelMethod("localhost", network.port, USER, PASSWORD)

    private fun reconnectThreads(): List<Thread> =
        liveThreads().filter { it.isAlive && it.name == "ssh-tunnel-reconnect" }

    /** Calls `endpoint()` until it throws [E]: before the loss is noticed, it still returns. */
    private inline fun <reified E : Exception> awaitFailure(manager: SshTunnelManager): E {
        var failure: E? = null
        await("endpoint() throws ${E::class.simpleName}") {
            try {
                manager.endpoint()
                false
            } catch (e: Exception) {
                if (e !is E) throw e
                failure = e
                true
            }
        }
        return failure!!
    }

    private fun assertStopped(client: SshClient) {
        await("$client is stopped") { !client.isStarted && client.isClosed }
    }

    private fun assertAllClientsStopped() {
        clients.forEach { assertStopped(it) }
    }

    private fun assertNoSshClientThreads(before: Set<Thread>) {
        await("no SSH client thread is left, of ${sshThreadsSince(before)}") {
            sshThreadsSince(before).isEmpty()
        }
    }

    // ---- sharing --------------------------------------------------------------------------

    @Test
    fun `concurrent callers of one configuration share one manager and one SSH session`() {
        startServer(listOf(host)).use { server ->
            val start = CountDownLatch(1)
            val callers: List<Future<Pair<SshTunnelManager, SshTunnelEndpoint>>> =
                (1..12).map {
                    executor.submit(
                        Callable {
                            start.await()
                            // Every caller builds its own, equal, configuration.
                            val manager: SshTunnelManager = registry.get(tunnelKey(server))
                            manager to manager.endpoint()
                        },
                    )
                }
            start.countDown()
            val results = callers.map { it.get(30, TimeUnit.SECONDS) }
            results.forEach {
                assertSame(results.first().first, it.first)
                assertEquals(results.first().second, it.second)
            }
            assertTrue(results.first().second.port > 0)
            assertEquals(1, server.sessions.get())
            assertEquals(1, clients.size)
            assertEquals(1, registry.size)
            // Asking again opens nothing.
            assertEquals(results.first().second, registry.get(tunnelKey(server)).endpoint())
            assertEquals(1, server.sessions.get())
        }
    }

    @Test
    fun `different configurations get different managers and SSH sessions`() {
        startServer(listOf(host)).use { server ->
            val first: SshTunnelManager = registry.get(tunnelKey(server))
            val otherDatabase: SshTunnelManager =
                registry.get(tunnelKey(server, remote = SshdSocketAddress("db.internal", 5433)))
            val otherOptions: SshTunnelManager =
                registry.get(
                    tunnelKey(
                        server,
                        options = SshConnectionOptions.DEFAULT.copy(idleTimeout = 3600.seconds),
                    ),
                )
            val otherTrust: SshTunnelManager =
                registry.get(tunnelKey(server, method = trusting(server, host)))
            val managers = listOf(first, otherDatabase, otherOptions, otherTrust)
            assertEquals(4, managers.toSet().size)
            val ports: List<Int> = managers.map { it.endpoint().port }
            assertEquals(4, ports.toSet().size, ports.toString())
            assertEquals(4, server.sessions.get())
            assertEquals(4, clients.size)
        }
    }

    @Test
    fun `the old entry points go through the manager and share its SSH session`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val method = passwordMethod(server)
                val first: TunnelSession =
                    createTunnelSession(echo.address, method, SshTestFixture.options)
                try {
                    val second: TunnelSession =
                        createTunnelSession(echo.address, method, SshTestFixture.options)
                    val manager: SshTunnelManager =
                        SshTunnelManager.of(echo.address.hostName, echo.address.port, method)
                    val endpoint: SshTunnelEndpoint = manager.endpoint()
                    assertEquals(1, server.sessions.get())
                    assertEquals(endpoint.port, first.address.port)
                    assertEquals(endpoint.host, first.address.hostName)
                    assertEquals(first.address, second.address)
                    assertEquals(
                        endpoint.toString(),
                        startTunnelAndGetEndpoint(method, echo.address.hostName, echo.address.port),
                    )
                    assertEquals(1, server.sessions.get())
                    assertEquals("ping", roundTrip(endpoint))
                    // Closing a session closes nothing: the manager owns the tunnel.
                    second.close()
                    first.close()
                    assertFalse(manager.isClosed)
                    assertEquals("ping", roundTrip(endpoint))
                    assertEquals(1, server.sessions.get())
                    manager.close()
                    await("the local port is free") { isFree(endpoint.port) }
                } finally {
                    SshTunnelManager.of(echo.address.hostName, echo.address.port, method).close()
                }
            }
        }
    }

    // ---- no tunnel ------------------------------------------------------------------------

    @Test
    fun `without a tunnel the manager hands out the database and owns nothing`() {
        val before: Set<Thread> = liveThreads()
        val registered: Int = SshTunnelManager.processRegistry.size
        for (method in listOf(SshNoTunnelMethod, null)) {
            val manager: SshTunnelManager = SshTunnelManager.of("db.internal", 5432, method)
            assertFalse(manager.isTunnelled)
            assertEquals(SshTunnelEndpoint("db.internal", 5432), manager.endpoint())
            assertEquals("db.internal:5432", manager.endpoint().toString())
            manager.close()
            manager.close()
            assertFalse(manager.isClosed)
            assertEquals(SshTunnelEndpoint("db.internal", 5432), manager.endpoint())
        }
        val configuration =
            object : SshTunnelConfiguration {
                override val realHost = " db.internal "
                override val realPort = 5432
                override val sshTunnel: SshTunnelMethodConfiguration? = SshNoTunnelMethod
                override val sshConnectionOptions = SshConnectionOptions.DEFAULT
            }
        assertEquals(
            SshTunnelEndpoint("db.internal", 5432),
            SshTunnelManager.of(configuration).endpoint(),
        )
        assertEquals(registered, SshTunnelManager.processRegistry.size)
        assertNoSshClientThreads(before)
    }

    @Test
    fun `the host is taken without surrounding white space, however it is handed in`() {
        startServer(listOf(host)).use { server ->
            val method = passwordMethod(server)
            val manager: SshTunnelManager = SshTunnelManager.of("db.internal", 5432, method)
            try {
                assertSame(manager, SshTunnelManager.of(" db.internal\t", 5432, method))
                val configuration =
                    object : SshTunnelConfiguration {
                        override val realHost = " db.internal "
                        override val realPort = 5432
                        override val sshTunnel = method
                        override val sshConnectionOptions = SshConnectionOptions.DEFAULT
                    }
                assertSame(manager, SshTunnelManager.of(configuration))
            } finally {
                manager.close()
            }
        }
        assertEquals(
            SshTunnelEndpoint("db.internal", 5432),
            SshTunnelManager.of(" db.internal ", 5432, null).endpoint(),
        )
    }

    @Test
    fun `an endpoint prints as a URL authority`() {
        assertEquals("db.internal:5432", SshTunnelEndpoint("db.internal", 5432).toString())
        assertEquals("127.0.0.1:5432", SshTunnelEndpoint("127.0.0.1", 5432).toString())
        assertEquals("[::1]:5439", SshTunnelEndpoint("::1", 5439).toString())
        assertEquals("[2001:db8::7]:5439", SshTunnelEndpoint("2001:db8::7", 5439).toString())
        assertEquals("[::1]:5439", SshTunnelEndpoint("[::1]", 5439).toString())
    }

    // ---- options --------------------------------------------------------------------------

    @Test
    fun `a caller that passes no options gets the keep-alive settings that sources get`() {
        assertEquals(SshConnectionOptions(1.seconds, 2.seconds, ZERO), SshConnectionOptions.DEFAULT)
        assertEquals(
            SshConnectionOptions.fromAdditionalProperties(emptyMap()),
            SshConnectionOptions.DEFAULT,
        )
        startServer(listOf(host)).use { server ->
            // A destination passes host, port and tunnel method; a source its configuration.
            val asDestination: SshTunnelManager =
                SshTunnelManager.of("db.internal", 5432, passwordMethod(server))
            try {
                val sourceConfiguration =
                    object : SshTunnelConfiguration {
                        override val realHost = "db.internal"
                        override val realPort = 5432
                        override val sshTunnel = passwordMethod(server)
                        override val sshConnectionOptions =
                            SshConnectionOptions.fromAdditionalProperties(emptyMap())
                    }
                assertSame(asDestination, SshTunnelManager.of(sourceConfiguration))
            } finally {
                asDestination.close()
            }
            // The settings reach the SSH client.
            registry.get(tunnelKey(server)).endpoint()
            val client: SshClient = clients.single()
            assertEquals(1.seconds, client.sessionHeartbeatInterval.toKotlinDuration())
            assertEquals(
                2.seconds,
                CoreModuleProperties.HEARTBEAT_INTERVAL.getRequired(client).toKotlinDuration(),
            )
            assertEquals(Duration.ZERO, CoreModuleProperties.IDLE_TIMEOUT.getRequired(client))
            assertEquals(true, CoreModuleProperties.SOCKET_KEEPALIVE.getRequired(client))
            // The keep-alive request asks for a reply; 15 of them, 30 seconds, may go unanswered.
            assertEquals(15, CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.getRequired(client))
            assertEquals(
                15,
                unansweredKeepAlivesAllowed(Duration.ofSeconds(2), Duration.ofSeconds(30)),
            )
            assertEquals(
                5,
                unansweredKeepAlivesAllowed(Duration.ofSeconds(7), Duration.ofSeconds(30)),
            )
            assertEquals(
                3,
                unansweredKeepAlivesAllowed(Duration.ofSeconds(20), Duration.ofSeconds(30)),
            )
        }
    }

    @Test
    fun `the keep-alive overrides of a configuration reach the SSH client`() {
        val overridden: SshConnectionOptions =
            SshConnectionOptions.fromAdditionalProperties(
                additionalPropertiesOf(
                    """
                    {"host": "db.internal",
                     "session_heartbeat_interval": 5000,
                     "global_heartbeat_interval": 7000,
                     "idle_timeout": 600000}
                    """,
                ),
            )
        assertEquals(SshConnectionOptions(5.seconds, 7.seconds, 10.minutes), overridden)
        // Zero switches each mechanism off, as before.
        val off: SshConnectionOptions =
            SshConnectionOptions.fromAdditionalProperties(
                additionalPropertiesOf(
                    """
                    {"session_heartbeat_interval": 0,
                     "global_heartbeat_interval": 0,
                     "idle_timeout": 0}
                    """,
                ),
            )
        assertEquals(SshConnectionOptions(ZERO, ZERO, ZERO), off)
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val endpoint: SshTunnelEndpoint =
                    registry.get(tunnelKey(server, echo.address, options = overridden)).endpoint()
                val client: SshClient = clients.single()
                assertEquals(5.seconds, client.sessionHeartbeatInterval.toKotlinDuration())
                assertEquals(
                    7.seconds,
                    CoreModuleProperties.HEARTBEAT_INTERVAL.getRequired(client).toKotlinDuration(),
                )
                assertEquals(
                    10.minutes,
                    CoreModuleProperties.IDLE_TIMEOUT.getRequired(client).toKotlinDuration(),
                )
                // 30 seconds without a reply end the session: 5 requests, 7 seconds apart.
                assertEquals(5, CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.getRequired(client))
                assertEquals("ping", roundTrip(endpoint))

                // Other options are another tunnel, with its own SSH client.
                val quiet: SshTunnelEndpoint =
                    registry.get(tunnelKey(server, echo.address, options = off)).endpoint()
                assertNotEquals(endpoint, quiet)
                val quietClient: SshClient = clients.last()
                assertNotSame(client, quietClient)
                assertEquals(Duration.ZERO, quietClient.sessionHeartbeatInterval)
                assertEquals(
                    Duration.ZERO,
                    CoreModuleProperties.HEARTBEAT_INTERVAL.getRequired(quietClient),
                )
                assertEquals(
                    Duration.ZERO,
                    CoreModuleProperties.IDLE_TIMEOUT.getRequired(quietClient),
                )
                // No global keep-alive request, so no reply is waited for: nothing is detected.
                assertEquals(
                    0,
                    CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.getRequired(quietClient),
                )
                assertEquals("ping", roundTrip(quiet))
            }
        }
    }

    @Test
    fun `a connection through the tunnel has no write timeout on its forwarded socket`() {
        // Every channel of the manager's SSH client; a forwarded connection is one of them.
        val channels = CopyOnWriteArrayList<Channel>()
        val watched =
            SshTunnelRegistry(policy = quickPolicy) { client ->
                client.addChannelListener(
                    object : ChannelListener {
                        override fun channelInitialized(channel: Channel) {
                            channels.add(channel)
                        }
                    },
                )
            }
        try {
            EchoServer().use { echo ->
                startServer(listOf(host)).use { server ->
                    val endpoint: SshTunnelEndpoint =
                        watched.get(tunnelKey(server, echo.address)).endpoint()
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 5_000)
                        socket.soTimeout = 5_000
                        socket.getOutputStream().write("ping".toByteArray())
                        socket.getOutputStream().flush()
                        assertEquals("ping", String(socket.getInputStream().readNBytes(4)))
                        // The connection is open: this is the socket that the forwarder accepted.
                        val forwarded: TcpipClientChannel =
                            channels.filterIsInstance<TcpipClientChannel>().single()
                        val port =
                            TcpipClientChannel::class
                                .java
                                .getDeclaredField("port")
                                .apply { isAccessible = true }
                                .get(forwarded) as ChannelToPortHandler
                        val accepted = port.portSession as MinaSession
                        // 0 is no timeout: the connection stays open while nobody reads it.
                        assertEquals(0, accepted.session.config.writeTimeout)
                    }
                }
            }
        } finally {
            watched.closeAll()
        }
    }

    // ---- close ----------------------------------------------------------------------------

    @Test
    fun `close stops the client and frees the port, and closing twice is harmless`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val before: Set<Thread> = liveThreads()
                val manager: SshTunnelManager = registry.get(tunnelKey(server, echo.address))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                assertEquals("ping", roundTrip(endpoint))
                assertFalse(isFree(endpoint.port))
                assertTrue(clients.single().isStarted)
                assertTrue(sshThreadsSince(before).isNotEmpty())

                manager.close()
                assertTrue(manager.isClosed)
                assertStopped(clients.single())
                await("the local port is free") { isFree(endpoint.port) }
                await("the bastion has no session") { server.sshd.activeSessions.isEmpty() }
                assertNoSshClientThreads(before)
                assertNull(roundTrip(endpoint))
                assertEquals(0, registry.size)

                // Twice, and from two threads at once.
                manager.close()
                val closers = (1..2).map { executor.submit { manager.close() } }
                closers.forEach { it.get(30, TimeUnit.SECONDS) }
                assertThrows(IllegalStateException::class.java) { manager.endpoint() }
                assertEquals(1, clients.size)

                // The registry hands out a new manager for the same configuration.
                val next: SshTunnelManager = registry.get(tunnelKey(server, echo.address))
                assertNotSame(manager, next)
                assertEquals("ping", roundTrip(next.endpoint()))
                assertEquals(2, server.sessions.get())
            }
        }
    }

    @Test
    fun `close ends an attempt that another thread is waiting for`() {
        // Accepts the connection and never answers: the client waits for the SSH handshake.
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { silentBastion ->
            val accepted = CopyOnWriteArrayList<Socket>()
            executor.submit {
                while (true) {
                    accepted.add(silentBastion.accept())
                }
            }
            val method =
                SshPasswordAuthTunnelMethod("localhost", silentBastion.localPort, USER, PASSWORD)
            val key = SshTunnelKey("db.internal", 5432, method, SshConnectionOptions.DEFAULT)
            val manager: SshTunnelManager = registry.get(key)
            val caller: Future<Result<SshTunnelEndpoint>> =
                executor.submit(Callable { runCatching { manager.endpoint() } })
            await("the client is connecting") { clients.isNotEmpty() && accepted.isNotEmpty() }
            assertFalse(caller.isDone)

            val closedAt: Long = System.nanoTime()
            manager.close()
            // Well before the 15 seconds after which the attempt would time out by itself.
            val outcome: Result<SshTunnelEndpoint> = caller.get(10, TimeUnit.SECONDS)
            val waited: Duration = Duration.ofNanos(System.nanoTime() - closedAt)
            assertInstanceOf(IllegalStateException::class.java, outcome.exceptionOrNull())
            assertTrue(waited < Duration.ofSeconds(10), waited.toString())
            assertAllClientsStopped()
            assertThrows(IllegalStateException::class.java) { manager.endpoint() }
            assertNotSame(manager, registry.get(key))
            accepted.forEach { it.close() }
        }
    }

    // ---- failed open ----------------------------------------------------------------------

    @Test
    fun `an open that fails on the host key leaves no client running`() {
        startServer(listOf(otherHost)).use { server ->
            val before: Set<Thread> = liveThreads()
            val manager: SshTunnelManager =
                registry.get(tunnelKey(server, method = trusting(server, host)))
            val refused: ConfigErrorException =
                assertThrows(ConfigErrorException::class.java) { manager.endpoint() }
            assertTrue(refused.message!!.contains("The SSH bastion is not trusted"))
            assertEquals(1, clients.size)
            assertAllClientsStopped()
            await("the bastion has no session") { server.sshd.activeSessions.isEmpty() }
            assertNoSshClientThreads(before)

            // The registry does not keep the manager, and the key or password in it, of a tunnel
            // that did not open.
            assertEquals(0, registry.size)
            // The manager is not closed: the next call tries again, and fails the same way.
            assertFalse(manager.isClosed)
            assertThrows(ConfigErrorException::class.java) { manager.endpoint() }
            assertEquals(2, clients.size)
            assertAllClientsStopped()
            assertEquals(0, registry.size)
            // Once the bastion presents the trusted key, the same manager opens the tunnel and
            // is the one manager of its configuration again.
            server.hostKeys = listOf(host)
            assertTrue(manager.endpoint().port > 0)
            assertEquals(3, clients.size)
            assertTrue(clients.last().isStarted)
            assertSame(manager, registry.get(tunnelKey(server, method = trusting(server, host))))
            assertEquals(1, registry.size)
        }
    }

    @Test
    fun `an open that fails on the login leaves no client running`() {
        startServer(listOf(host)).use { server ->
            val before: Set<Thread> = liveThreads()
            server.acceptPassword = false
            val manager: SshTunnelManager = registry.get(tunnelKey(server))
            val refused: ConfigErrorException =
                assertThrows(ConfigErrorException::class.java) { manager.endpoint() }
            assertTrue(refused.message!!.contains("refused the login"), refused.message)
            assertEquals(1, clients.size)
            // The password went to the bastion once, not once per authentication method.
            assertEquals(listOf(PASSWORD), server.passwordAttempts)
            assertAllClientsStopped()
            await("the bastion has no session") { server.sshd.activeSessions.isEmpty() }
            assertNoSshClientThreads(before)

            server.acceptPassword = true
            assertTrue(manager.endpoint().port > 0)
        }
    }

    @Test
    fun `an open that fails on the network or on the settings leaves no client running`() {
        val before: Set<Thread> = liveThreads()
        // Nothing listens on the bastion port.
        val freePort: Int =
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val unreachable = SshPasswordAuthTunnelMethod("localhost", freePort, USER, PASSWORD)
        val key = SshTunnelKey("db.internal", 5432, unreachable, SshConnectionOptions.DEFAULT)
        val failure: TransientErrorException =
            assertThrows(TransientErrorException::class.java) { registry.get(key).endpoint() }
        assertTrue(
            failure.message!!.startsWith(
                "${SSH_JUMP_SERVER_UNREACHABLE_MESSAGE_PREFIX}localhost:$freePort. ",
            ),
            failure.message,
        )
        assertEquals(1, clients.size)
        assertAllClientsStopped()
        // A private key that cannot be read is reported before a client exists.
        val badKey = SshKeyAuthTunnelMethod("localhost", freePort, USER, "not a private key")
        assertThrows(ConfigErrorException::class.java) {
            registry.get(key.copy(method = badKey)).endpoint()
        }
        assertEquals(1, clients.size)
        assertNoSshClientThreads(before)
    }

    @Test
    fun `a jump server that cannot be reached is not remembered, and every call dials again`() {
        // A cool-down that never ends: what is remembered here is thrown without dialling.
        val policy = quickPolicy.copy(failureCooldown = Duration.ofHours(1))
        val patient = SshTunnelRegistry(policy = policy) { clients.add(it) }
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                Network(server.port).use { network ->
                    try {
                        // The bastion is down: its port takes a connection and closes it.
                        network.mode = Network.Mode.DOWN
                        val key = tunnelKey(server, echo.address, through(network))
                        val unreachable =
                            sshJumpServerUnreachableMessage("localhost:${network.port}")
                        val manager: SshTunnelManager = patient.get(key)
                        for (dials in 1..3) {
                            val failure: TransientErrorException =
                                assertThrows(TransientErrorException::class.java) {
                                    manager.endpoint()
                                }
                            assertEquals(unreachable, failure.message)
                            assertInstanceOf(SshException::class.java, failure.cause)
                            // Each call contacted the bastion, and left nothing behind.
                            assertEquals(dials, clients.size)
                            assertAllClientsStopped()
                            assertNull(patient.rememberedFailure(key))
                            assertEquals(0, patient.size)
                        }
                        assertEquals(0, server.sessions.get())
                        assertTrue(reconnectThreads().isEmpty())
                        // Callers that wait for one attempt share its outcome: the same message,
                        // each with an exception of its own.
                        val gate = CountDownLatch(1)
                        val waiting: List<Future<Throwable>> =
                            (1..4).map {
                                executor.submit(
                                    Callable<Throwable> {
                                        gate.await()
                                        assertThrows(TransientErrorException::class.java) {
                                            patient.get(key).endpoint()
                                        }
                                    },
                                )
                            }
                        gate.countDown()
                        val shared: List<Throwable> = waiting.map { it.get(30, TimeUnit.SECONDS) }
                        assertEquals(setOf(unreachable), shared.map { it.message }.toSet())
                        assertEquals(4, shared.toSet().size)
                        shared.forEach { assertInstanceOf(SshException::class.java, it.cause) }
                        shared.forEach { assertInstanceOf(SshTunnelError::class.java, it) }
                        assertNull(patient.rememberedFailure(key))

                        // The bastion is back: the next call opens the tunnel, in the cool-down.
                        network.mode = Network.Mode.UP
                        val endpoint: SshTunnelEndpoint = manager.endpoint()
                        assertEquals("up", roundTrip(endpoint, "up"))
                        assertEquals(1, server.sessions.get())
                        assertSame(manager, patient.get(key))
                    } finally {
                        patient.closeAll()
                    }
                }
            }
        }
    }

    // ---- reconnect ------------------------------------------------------------------------

    @Test
    fun `a session that the bastion ends is re-established on the same local port`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val manager: SshTunnelManager =
                    registry.get(tunnelKey(server, echo.address, trusting(server, host)))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                assertEquals("before", roundTrip(endpoint, "before"))

                // A connection that is open through the tunnel when the session is lost, as a
                // connection pool has them.
                Socket().use { held ->
                    held.connect(InetSocketAddress(endpoint.host, endpoint.port), 5_000)
                    held.soTimeout = 5_000
                    held.getOutputStream().write("held".toByteArray())
                    assertEquals("held", String(held.getInputStream().readNBytes(4)))

                    server.killSessions()
                    // Nobody asks the manager: the pool keeps the address it was given.
                    await("data flows through $endpoint again") {
                        roundTrip(endpoint, "after") == "after"
                    }
                    // The held connection ended with the session; it is not carried over.
                    val ended: Boolean =
                        try {
                            held.getInputStream().read() == -1
                        } catch (_: SocketTimeoutException) {
                            false
                        } catch (_: IOException) {
                            true
                        }
                    assertTrue(ended)
                }
                assertEquals(2, server.sessions.get())
                assertEquals(endpoint, manager.endpoint())
                assertEquals(2, clients.size)
                assertStopped(clients.first())
                assertTrue(clients.last().isStarted)

                // And again, this time found by the caller that asks for the endpoint.
                server.killSessions()
                await("the manager returns a live tunnel") {
                    manager.endpoint() == endpoint && roundTrip(endpoint, "again") == "again"
                }
                assertEquals(3, server.sessions.get())
                assertEquals(1, registry.size)
            }
        }
    }

    @Test
    fun `a lost session is re-established before anything about it is logged`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                LogCapture().use { logs ->
                    val manager: SshTunnelManager =
                        registry.get(tunnelKey(server, echo.address, trusting(server, host)))
                    val endpoint: SshTunnelEndpoint = manager.endpoint()
                    val bastion = "localhost:${server.port}"
                    assertEquals("before", roundTrip(endpoint, "before"))
                    val linesOfTheOpening: List<String> = logs.all()

                    // Nobody reads the output of the connector from here on: no log call of the
                    // tunnel code returns.
                    logs.blockOutput()
                    server.killSessions()
                    await("a new SSH session is established") { server.sessions.get() == 2 }
                    await("data flows through $endpoint again") {
                        roundTrip(endpoint, "after") == "after"
                    }
                    // Only then does the reconnect say that the session was lost, and that log
                    // call does not return.
                    val lostLine =
                        "The SSH session of the tunnel through the bastion $bastion was lost. " +
                            "Re-establishing the tunnel on $endpoint."
                    await("the reconnect logs that the session was lost") {
                        logs.blockedCalls().isNotEmpty()
                    }
                    assertEquals(listOf(lostLine), logs.blockedCalls())
                    assertEquals(1, reconnectThreads().size)
                    assertEquals(linesOfTheOpening, logs.all())
                    // The tunnel works meanwhile, also for a caller that asks the manager: the
                    // lock is not held by the thread whose log call does not return.
                    val asked: Future<SshTunnelEndpoint> =
                        executor.submit(Callable { manager.endpoint() })
                    assertEquals(endpoint, asked.get(15, TimeUnit.SECONDS))
                    assertEquals("still", roundTrip(endpoint, "still"))
                    assertEquals(2, server.sessions.get())
                    assertEquals(listOf(lostLine), logs.blockedCalls())

                    // The output is read again: the loss, what the attempt did and its outcome
                    // are logged, in that order.
                    logs.unblockOutput()
                    await("the reconnect is over") { reconnectThreads().isEmpty() }
                    val lines: List<String> = logs.all().drop(linesOfTheOpening.size)
                    assertEquals(8, lines.size, lines.toString())
                    assertEquals(
                        listOf(
                            lostLine,
                            "Closing SSH client session.",
                            "Closing SSH client.",
                            "Creating SSH client.",
                            "Creating SSH client session.",
                            "Established tunneling session to ${echo.address}.",
                        ),
                        lines.take(6),
                    )
                    assertTrue(
                        lines[6].startsWith("Port forwarding started on ") &&
                            lines[6].endsWith(":${endpoint.port}."),
                        lines[6],
                    )
                    assertTrue(
                        Regex(
                                Regex.escape(
                                    "The SSH tunnel through the bastion $bastion is " +
                                        "re-established on $endpoint, after 1 attempts in ",
                                ) + "\\d+ seconds\\.",
                            )
                            .matches(lines[7]),
                        lines[7],
                    )
                }
            }
        }
    }

    @Test
    fun `held log lines are written on release, in order, and at once from then on`() {
        val written = CopyOnWriteArrayList<String>()
        val held = SshHeldLog()
        held.log { written.add("first") }
        held.log { written.add("second") }
        assertEquals(emptyList<String>(), written)
        held.release()
        assertEquals(listOf("first", "second"), written)
        held.log { written.add("third") }
        held.release()
        assertEquals(listOf("first", "second", "third"), written)
        SshHeldLog.NONE.log { written.add("at once") }
        assertEquals("at once", written.last())
    }

    @Test
    fun `a tunnel whose bastion is verified by a host certificate is re-established`() {
        val ca: KeyPair = key("manager-ca")
        val otherCa: KeyPair = key("manager-other-ca")
        val certificate = SshTestFixture.certificate(ca, host.public)
        EchoServer().use { echo ->
            startServer(listOf(host), listOf(certificate)).use { server ->
                val method = passwordMethod(server).copy(trustedHostCaKeys = publicKeyLine(ca))
                val manager: SshTunnelManager =
                    registry.get(tunnelKey(server, echo.address, method))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                server.killSessions()
                await("data flows through $endpoint again") { roundTrip(endpoint) == "ping" }
                assertEquals(
                    List(2) { "ssh-ed25519-cert-v01@openssh.com" },
                    server.hostKeyAlgorithms,
                )

                // A certificate from another authority is refused on a reconnect as on the first
                // connection.
                server.certificates = listOf(SshTestFixture.certificate(otherCa, host.public))
                server.killSessions()
                val refused: ConfigErrorException = awaitFailure(manager)
                assertTrue(refused.message!!.contains("not one of the trusted host CA keys"))
                assertNull(roundTrip(endpoint))
            }
        }
    }

    @Test
    fun `a bastion that returns after a long outage is used again without anybody asking`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                Network(server.port).use { network ->
                    LogCapture().use { logs ->
                        val manager: SshTunnelManager =
                            registry.get(tunnelKey(server, echo.address, through(network)))
                        val endpoint: SshTunnelEndpoint = manager.endpoint()
                        assertEquals("ping", roundTrip(endpoint))

                        network.goDown()
                        // Far more attempts than a bounded reconnect would make.
                        await("the reconnect keeps trying") { clients.size > 40 }
                        assertNull(roundTrip(endpoint))
                        assertEquals(1, reconnectThreads().size)
                        // The first failed attempts are logged, then one in twenty.
                        val logged: List<String> =
                            logs.warnings().filter { it.contains("to re-establish the SSH tunnel") }
                        assertTrue(logged.size in 5..7, logged.toString())
                        assertTrue(logged.first().startsWith("Attempt 1 to re-establish"))
                        // The loss is logged when the first attempt is over, right before it.
                        val warnings: List<String> = logs.warnings()
                        val lostAt: Int =
                            warnings.indexOf(
                                "The SSH session of the tunnel through the bastion " +
                                    "localhost:${network.port} was lost. Re-establishing the " +
                                    "tunnel on $endpoint.",
                            )
                        assertTrue(lostAt >= 0, warnings.toString())
                        assertEquals(logged.first(), warnings[lostAt + 1])

                        // Nobody calls endpoint(): a pool only knows the address.
                        network.mode = Network.Mode.UP
                        await("data flows through $endpoint again") {
                            roundTrip(endpoint) == "ping"
                        }
                        await("the reconnect is over") { reconnectThreads().isEmpty() }
                        assertEquals(endpoint, manager.endpoint())
                        assertEquals(2, server.sessions.get())
                    }
                }
            }
        }
    }

    @Test
    fun `a caller is told after a bounded wait why the tunnel is still down`() {
        val server: Server = startServer(listOf(host))
        val manager: SshTunnelManager = registry.get(tunnelKey(server))
        val endpoint: SshTunnelEndpoint = manager.endpoint()
        val bastion = "localhost:${server.port}"
        server.close()

        val startedAt: Long = System.nanoTime()
        val failure: TransientErrorException = awaitFailure(manager)
        val waited: Duration = Duration.ofNanos(System.nanoTime() - startedAt)
        val message: String = failure.message!!
        assertTrue(
            message.startsWith("The SSH tunnel through the bastion $bastion was lost "),
            message,
        )
        assertTrue(message.contains(" seconds ago and is not re-established yet: "), message)
        assertTrue(
            message.contains(" attempts failed, the latest because ConnectException: Connection"),
            message,
        )
        assertTrue(message.endsWith(". The connector keeps trying."), message)
        // The message is about the lost tunnel. The causes say what the latest attempt failed
        // with, each once: the attempt, the unreachable jump server, and the library's exception.
        assertFalse(message.contains(SSH_JUMP_SERVER_UNREACHABLE_MESSAGE_PREFIX), message)
        val causes: List<Throwable> = generateSequence(failure.cause) { it.cause }.toList()
        assertEquals(
            listOf(
                SshTunnelAttemptFailure::class.java,
                SshTunnelTransientErrorException::class.java,
                SshException::class.java,
                ConnectException::class.java,
            ),
            causes.map { it.javaClass },
        )
        assertEquals(sshJumpServerUnreachableMessage(bastion), causes[1].message)
        // The wait of the policy, two seconds, and not much more.
        assertTrue(waited >= quickPolicy.callerWait, waited.toString())
        assertTrue(waited < Duration.ofSeconds(20), waited.toString())
        // The manager is not closed, keeps trying, and says the same when it is asked again.
        assertFalse(manager.isClosed)
        assertEquals(1, reconnectThreads().size)
        assertThrows(TransientErrorException::class.java) { manager.endpoint() }
        await("the local port is free") { isFree(endpoint.port) }
    }

    @Test
    fun `close ends a background reconnect, between attempts and during one`() {
        startServer(listOf(host)).use { server ->
            Network(server.port).use { network ->
                // Between attempts: the bastion is down, every attempt fails at once.
                val first: SshTunnelManager =
                    registry.get(tunnelKey(server, method = through(network)))
                val firstEndpoint: SshTunnelEndpoint = first.endpoint()
                network.goDown()
                await("the reconnect is under way") { clients.size > 5 }
                first.close()
                await("the reconnect is over") { reconnectThreads().isEmpty() }
                assertAllClientsStopped()
                val attempts: Int = clients.size
                assertThrows(IllegalStateException::class.java) { first.endpoint() }
                await("the local port is free") { isFree(firstEndpoint.port) }
                assertEquals(attempts, clients.size)
                assertEquals(0, registry.size)

                // During an attempt: the network drops every packet, so the attempt waits for
                // the handshake, for up to 15 seconds.
                network.mode = Network.Mode.UP
                val second: SshTunnelManager =
                    registry.get(tunnelKey(server, method = through(network)))
                second.endpoint()
                network.mode = Network.Mode.SILENT
                network.cutOpenConnections()
                await("an attempt waits for the bastion") {
                    clients.size > attempts + 1 && clients.last().isStarted
                }
                val closedAt: Long = System.nanoTime()
                second.close()
                await("the reconnect is over") { reconnectThreads().isEmpty() }
                val waited: Duration = Duration.ofNanos(System.nanoTime() - closedAt)
                assertTrue(waited < Duration.ofSeconds(10), waited.toString())
                assertAllClientsStopped()
            }
        }
    }

    @Test
    fun `a timeout on a reconnect is repeated and is not reported as a configuration mistake`() {
        // Long enough for a handshake on a slow machine, short enough to see three time out.
        val policy =
            quickPolicy.copy(
                attemptTimeout = Duration.ofSeconds(3),
                callerWait = Duration.ofSeconds(8),
            )
        val impatient = SshTunnelRegistry(policy = policy) { clients.add(it) }
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                Network(server.port).use { network ->
                    val manager: SshTunnelManager =
                        impatient.get(tunnelKey(server, echo.address, through(network)))
                    try {
                        val endpoint: SshTunnelEndpoint = manager.endpoint()
                        // The bastion is there and nothing comes back from it.
                        network.mode = Network.Mode.SILENT
                        network.cutOpenConnections()
                        val failure: TransientErrorException = awaitFailure(manager)
                        assertTrue(
                            failure.message!!.endsWith(
                                " attempts failed, the latest because the bastion did not " +
                                    "answer in time. The connector keeps trying.",
                            ),
                            failure.message,
                        )
                        assertFalse(failure.message!!.contains("double check"), failure.message)
                        assertTrue(clients.size > 2, clients.toString())
                        assertEquals(1, server.sessions.get())

                        network.mode = Network.Mode.UP
                        await("data flows through $endpoint again") {
                            roundTrip(endpoint) == "ping"
                        }
                    } finally {
                        impatient.closeAll()
                    }
                }
            }
        }
    }

    @Test
    fun `a bastion that stops answering without closing the connection is noticed`() {
        // Keep-alive requests every 100 ms; a second without a reply ends the session.
        val options =
            SshConnectionOptions(
                sessionHeartbeatInterval = 100.milliseconds,
                globalHeartbeatInterval = 100.milliseconds,
                idleTimeout = ZERO,
            )
        val policy = quickPolicy.copy(silentAfter = Duration.ofSeconds(1))
        val watchful = SshTunnelRegistry(policy = policy) { clients.add(it) }
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                Network(server.port).use { network ->
                    val key = tunnelKey(server, echo.address, through(network), options)
                    val manager: SshTunnelManager = watchful.get(key)
                    try {
                        val endpoint: SshTunnelEndpoint = manager.endpoint()
                        assertEquals(
                            10,
                            CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.getRequired(
                                clients.single(),
                            ),
                        )
                        // A healthy session outlives many times the allowed silence: the bastion
                        // answers the requests, with "request failed", which counts.
                        val openedAt: Long = System.nanoTime()
                        await("three seconds of keep-alive requests are answered") {
                            assertEquals(1, server.sessions.get())
                            assertTrue(clients.single().isStarted)
                            System.nanoTime() - openedAt > Duration.ofSeconds(3).toNanos()
                        }
                        assertEquals("ping", roundTrip(endpoint))

                        // No FIN, no RST: the packets of the open connection are lost.
                        val lostAt: Long = System.nanoTime()
                        network.loseOpenConnections()
                        await("the tunnel is re-established over a new connection") {
                            server.sessions.get() == 2 && roundTrip(endpoint) == "ping"
                        }
                        val noticedIn: Duration = Duration.ofNanos(System.nanoTime() - lostAt)
                        // Not at the first request that goes unanswered: the client ends the
                        // session at the eleventh request after the last reply, a second after
                        // the loss. The bound leaves 100 ms for a timer that runs late.
                        assertTrue(noticedIn >= Duration.ofMillis(900), noticedIn.toString())
                        assertEquals(endpoint, manager.endpoint())
                        assertStopped(clients.first())
                    } finally {
                        watchful.closeAll()
                    }
                }
            }
        }
    }

    @Test
    fun `a reconnect to a bastion whose host key changed fails with the config error`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val manager: SshTunnelManager =
                    registry.get(tunnelKey(server, echo.address, trusting(server, host)))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                assertEquals("ping", roundTrip(endpoint))

                server.hostKeys = listOf(otherHost)
                server.killSessions()
                val refused: ConfigErrorException = awaitFailure(manager)
                assertEquals(
                    "The SSH bastion is not trusted: the host key is not one of the trusted " +
                        "host keys. It presented the host key ssh-ed25519 " +
                        "${fingerprint(otherHost)}. Expected one of the Trusted Host Keys " +
                        "(ssh-ed25519 ${fingerprint(host)})." +
                        SshTestFixture.NOT_TRUSTED_ADVICE,
                    refused.message,
                )
                // Nothing is forwarded to a bastion that is not trusted, on this or another port,
                // and the background reconnect does not go on asking it.
                assertNull(roundTrip(endpoint))
                await("the reconnect is over") { reconnectThreads().isEmpty() }
                assertAllClientsStopped()
                await("the local port is free") { isFree(endpoint.port) }
                assertThrows(ConfigErrorException::class.java) { manager.endpoint() }

                // The trusted bastion is back: same manager, same port.
                server.hostKeys = listOf(host)
                assertEquals(endpoint, manager.endpoint())
                assertEquals("ping", roundTrip(endpoint))

                // Somebody who has the public host key and not the private one answers in the
                // bastion's place: refused as well, and not asked again in the background.
                server.hostKeys = listOf(KeyPair(host.public, otherHost.private))
                server.killSessions()
                val unproven: ConfigErrorException = awaitFailure(manager)
                assertTrue(
                    unproven.message!!.startsWith("The SSH bastion could not prove that it holds"),
                    unproven.message,
                )
                await("the reconnect is over") { reconnectThreads().isEmpty() }
                assertNull(roundTrip(endpoint))
            }
        }
    }

    @Test
    fun `a refusal is remembered, and the bastion is not contacted again during the cool-down`() {
        val policy = quickPolicy.copy(failureCooldown = Duration.ofHours(1))
        val patient = SshTunnelRegistry(policy = policy) { clients.add(it) }
        startServer(listOf(host)).use { server ->
            try {
                // A first connection that is refused for its login.
                server.acceptPassword = false
                val first: List<ConfigErrorException> =
                    (1..5).map {
                        assertThrows(ConfigErrorException::class.java) {
                            patient.get(tunnelKey(server)).endpoint()
                        }
                    }
                assertEquals(1, first.map { it.message }.toSet().size)
                assertEquals(5, first.toSet().size)
                // Each of them is still recognised as an error of the tunnel.
                first.forEach { assertInstanceOf(SshTunnelError::class.java, it) }
                assertEquals(1, server.sessions.get())
                assertEquals(listOf(PASSWORD), server.passwordAttempts)
                assertEquals(1, clients.size)
                assertEquals(0, patient.size)
                // Another configuration is another matter.
                server.acceptPassword = true
                val other = tunnelKey(server, remote = SshdSocketAddress("db.internal", 5433))
                assertTrue(patient.get(other).endpoint().port > 0)

                // A reconnect that is refused for its host key.
                val manager: SshTunnelManager =
                    patient.get(tunnelKey(server, method = trusting(server, host)))
                manager.endpoint()
                server.hostKeys = listOf(otherHost)
                server.killSessions()
                awaitFailure<ConfigErrorException>(manager)
                val sessions: Int = server.sessions.get()
                repeat(5) { assertThrows(ConfigErrorException::class.java) { manager.endpoint() } }
                assertEquals(sessions, server.sessions.get())
                await("the reconnect is over") { reconnectThreads().isEmpty() }
            } finally {
                patient.closeAll()
            }
        }
    }

    @Test
    fun `a login that is refused on a reconnect is transient and is tried again`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val manager: SshTunnelManager = registry.get(tunnelKey(server, echo.address))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                assertEquals(listOf(PASSWORD), server.passwordAttempts)

                // The bastion that took this login a moment ago refuses it now.
                server.acceptPassword = false
                server.killSessions()
                val failure: TransientErrorException = awaitFailure(manager)
                assertTrue(
                    failure.message!!.endsWith(
                        " attempts failed, the latest because the bastion refused the login of " +
                            "user '$USER' with the configured password. The connector keeps " +
                            "trying.",
                    ),
                    failure.message,
                )
                // The password goes to the bastion once per connection, and the connections go on.
                val passwords: Int = server.passwordAttempts.size
                assertTrue(passwords > 2, passwords.toString())
                assertTrue(passwords <= server.sessions.get())
                assertEquals(1, reconnectThreads().size)

                server.acceptPassword = true
                await("data flows through $endpoint again") { roundTrip(endpoint) == "ping" }
                assertEquals(endpoint, manager.endpoint())
            }
        }
    }

    @Test
    fun `a local port that something else holds is reported, and the tunnel does not move`() {
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                Network(server.port).use { network ->
                    val manager: SshTunnelManager =
                        registry.get(tunnelKey(server, echo.address, through(network)))
                    val endpoint: SshTunnelEndpoint = manager.endpoint()
                    network.goDown()
                    await("the lost connection is closed") {
                        clients.size > 1 && !clients.first().isStarted && isFree(endpoint.port)
                    }

                    ServerSocket(endpoint.port, 1, InetAddress.getLoopbackAddress()).use {
                        network.mode = Network.Mode.UP
                        val failure: TransientErrorException = awaitFailure(manager)
                        assertEquals(
                            "The SSH tunnel through the bastion localhost:${network.port} was " +
                                "lost, and it cannot be re-established on its local port " +
                                "${endpoint.port}: the port is in use by something else. The " +
                                "database connections of this run point at that port, so the " +
                                "tunnel does not move to another one. The connector keeps trying.",
                            failure.message,
                        )
                        // The bind is tried again and again, and no other port is taken.
                        assertTrue(server.sessions.get() > 2)
                    }
                    // The port is free again: the next attempt takes it, without anybody asking.
                    await("data flows through $endpoint again") { roundTrip(endpoint) == "ping" }
                    assertEquals(endpoint, manager.endpoint())
                }
            }
        }
    }

    @Test
    fun `a session that is lost again and again is re-established more and more slowly`() {
        val policy =
            quickPolicy.copy(
                initialPause = Duration.ofMillis(50),
                maxPause = Duration.ofMillis(200),
                stableAfter = Duration.ofHours(1),
            )
        val flapping = SshTunnelRegistry(policy = policy) { clients.add(it) }
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                val manager: SshTunnelManager = flapping.get(tunnelKey(server, echo.address))
                try {
                    val endpoint: SshTunnelEndpoint = manager.endpoint()
                    val startedAt: Long = System.nanoTime()
                    // Six short-lived sessions in a row, each followed by a reconnect that
                    // nobody asked for. The pauses before them: 0, 50, 100, 200, 200, 200 ms.
                    for (sessions in 2..7) {
                        server.killSessions()
                        await("session $sessions carries data") {
                            server.sessions.get() == sessions && roundTrip(endpoint) == "ping"
                        }
                    }
                    val elapsed: Duration = Duration.ofNanos(System.nanoTime() - startedAt)
                    // The sum of the pauses, each of which is waited out to the nanosecond.
                    assertTrue(elapsed >= Duration.ofMillis(750), elapsed.toString())
                    assertEquals(endpoint, manager.endpoint())
                } finally {
                    flapping.closeAll()
                }
            }
        }
    }

    @Test
    fun `the pauses between reconnect attempts double up to the maximum and stay there`() {
        val policy = SshTunnelReconnectPolicy.DEFAULT
        assertEquals(
            listOf(0L, 1L, 2L, 4L, 8L, 16L, 16L, 16L),
            (1..8).map { policy.pauseBefore(it).toSeconds() },
        )
        assertEquals(16L, policy.pauseBefore(10_000).toSeconds())
        assertEquals(Duration.ZERO, policy.pauseBefore(0))
        assertEquals(Duration.ofSeconds(60), policy.callerWait)
        assertEquals(Duration.ofSeconds(30), policy.failureCooldown)
        assertEquals(Duration.ofSeconds(30), policy.silentAfter)
        assertEquals(Duration.ofSeconds(15), policy.attemptTimeout)
    }

    // ---- callers --------------------------------------------------------------------------

    @Test
    fun `a caller that is interrupted or closed is not the outcome of the callers that wait`() {
        startServer(listOf(host)).use { server ->
            Network(server.port).use { network ->
                // Every caller waits: the first one for the handshake, the others for the first.
                network.mode = Network.Mode.SILENT
                val key = tunnelKey(server, method = through(network))
                val manager: SshTunnelManager = registry.get(key)
                val opener = CompletableFuture<Thread>()
                val first: Future<Result<SshTunnelEndpoint>> =
                    executor.submit(
                        Callable {
                            opener.complete(Thread.currentThread())
                            runCatching { manager.endpoint() }
                        },
                    )
                await("the first caller is connecting") { clients.size == 1 }
                val waiters: List<Future<Result<SshTunnelEndpoint>>> =
                    (1..3).map { executor.submit(Callable { runCatching { manager.endpoint() } }) }
                await("the other callers wait") {
                    liveThreads().count { it.state == Thread.State.WAITING && inEndpoint(it) } == 3
                }

                // The first caller is interrupted. The network is up by now, and one of the
                // callers that waited opens the tunnel; none of them gets the interruption.
                network.mode = Network.Mode.UP
                opener.get().interrupt()
                val interrupted: Throwable? = first.get(30, TimeUnit.SECONDS).exceptionOrNull()
                assertTrue(isInterruption(checkNotNull(interrupted)), interrupted.toString())
                val endpoints = waiters.map { it.get(30, TimeUnit.SECONDS).getOrThrow() }
                assertEquals(1, endpoints.toSet().size)
                assertEquals(1, server.sessions.get())
                assertSame(manager, registry.get(key))
            }
        }
    }

    private fun inEndpoint(thread: Thread): Boolean =
        thread.stackTrace.any {
            it.className == SshTunnelManager::class.java.name && it.methodName == "endpoint"
        }

    // ---- logging --------------------------------------------------------------------------

    @Test
    fun `a bastion that is not verified is reported once per manager, across callers and reconnects`() {
        // Keys of this test alone, so that its warnings can be told from any other.
        val unverified: KeyPair = key("manager-unverified-host")
        val replaced: KeyPair = key("manager-unverified-replaced-host")
        fun warnings(logs: LogCapture, hostKey: KeyPair): List<String> =
            logs.warnings().filter {
                it.startsWith("The identity of the SSH bastion is not verified") &&
                    it.contains("it presented the host key ssh-ed25519 ${fingerprint(hostKey)} ")
            }
        EchoServer().use { echo ->
            startServer(listOf(unverified)).use { server ->
                LogCapture().use { logs ->
                    val callers =
                        (1..6).map {
                            executor.submit(
                                Callable {
                                    registry.get(tunnelKey(server, echo.address)).endpoint()
                                },
                            )
                        }
                    val endpoint: SshTunnelEndpoint =
                        callers.map { it.get(30, TimeUnit.SECONDS) }[0]
                    assertEquals(1, warnings(logs, unverified).size)

                    for (sessions in 2..3) {
                        server.killSessions()
                        await("session $sessions carries data") {
                            server.sessions.get() == sessions && roundTrip(endpoint) == "ping"
                        }
                    }
                    assertEquals(
                        listOf(
                            "The identity of the SSH bastion is not verified: it presented the " +
                                "host key ssh-ed25519 ${fingerprint(unverified)} and no trusted " +
                                "host key is configured. Set Trusted Host Keys to pin it.",
                        ),
                        warnings(logs, unverified),
                    )

                    // Another key is news, and is reported once as well.
                    server.hostKeys = listOf(replaced)
                    for (sessions in 4..5) {
                        server.killSessions()
                        await("session $sessions carries data") {
                            server.sessions.get() == sessions && roundTrip(endpoint) == "ping"
                        }
                    }
                    assertEquals(
                        listOf(
                            "The identity of the SSH bastion is not verified: it presented the " +
                                "host key ssh-ed25519 ${fingerprint(replaced)} and no trusted " +
                                "host key is configured. This is not the host key it presented " +
                                "before (ssh-ed25519 ${fingerprint(unverified)}). " +
                                "Set Trusted Host Keys to pin it.",
                        ),
                        warnings(logs, replaced),
                    )
                    assertEquals(1, warnings(logs, unverified).size)
                }
            }
        }
    }

    @Test
    fun `the manager prints and logs hosts and ports only`() {
        val login: KeyPair = key("manager-login")
        val privateKey: String = PrivateKeys.openSsh(login)
        val keyBody: String = privateKey.lines()[1]
        startServer(listOf(host)).use { server ->
            server.acceptedUserKeys = listOf(login.public)
            LogCapture().use { logs ->
                val withPassword: SshTunnelManager = registry.get(tunnelKey(server))
                val withKey: SshTunnelManager =
                    registry.get(tunnelKey(server, method = keyMethod(server, privateKey)))
                val endpoint: SshTunnelEndpoint = withPassword.endpoint()
                withKey.endpoint()
                server.killSessions()
                await("both tunnels are re-established") { server.sessions.get() == 4 }
                assertEquals(
                    "SshTunnelManager(remote=db.internal:5432, bastion=localhost:${server.port}, " +
                        "local=$endpoint, closed=false)",
                    withPassword.toString(),
                )
                val printed: String =
                    (logs.all() + withPassword.toString() + withKey.toString()).joinToString("\n")
                assertFalse(printed.contains(PASSWORD))
                assertFalse(printed.contains(keyBody))
                assertFalse(printed.contains(USER))
            }
        }
    }

    @Test
    fun `a tunnel method prints which settings are set and never their values`() {
        val privateKey: String =
            PrivateKeys.openSsh(key("manager-login"), SshTestFixture.PASSPHRASE)
        val withKey =
            SshKeyAuthTunnelMethod(
                host = "bastion.example.com",
                port = 22,
                user = USER,
                key = privateKey,
                sshKeyPassphrase = SshTestFixture.PASSPHRASE,
                trustedHostKeys = publicKeyLine(host),
            )
        assertEquals(
            "SshKeyAuthTunnelMethod(host=bastion.example.com, port=22, user=$USER, key=set, " +
                "sshKeyPassphrase=set, trustedHostKeys=set, trustedHostCaKeys=unset)",
            withKey.toString(),
        )
        val withPassword = SshPasswordAuthTunnelMethod("bastion.example.com", 22, USER, PASSWORD)
        assertEquals(
            "SshPasswordAuthTunnelMethod(host=bastion.example.com, port=22, user=$USER, " +
                "password=set, trustedHostKeys=unset, trustedHostCaKeys=unset)",
            withPassword.toString(),
        )
        assertEquals("SshNoTunnelMethod", SshNoTunnelMethod.toString())
        // Still data classes: equal by value, and what a string template or a log line prints
        // of them, or of anything that holds them, has no secret in it.
        assertEquals(withPassword, withPassword.copy())
        assertNotEquals(withPassword, withPassword.copy(password = "another"))
        val key = SshTunnelKey("db.internal", 5432, withKey, SshConnectionOptions.DEFAULT)
        val printed = "$withKey $withPassword ${listOf(withKey, withPassword)} $key ${key.digest()}"
        assertFalse(printed.contains(PASSWORD))
        assertFalse(printed.contains(SshTestFixture.PASSPHRASE))
        assertFalse(printed.contains(privateKey.lines()[1]))
        // The digest tells configurations apart without holding them.
        assertEquals(key.digest(), key.copy().digest())
        assertEquals(64, key.digest().length)
        val digests =
            listOf(
                key,
                key.copy(remotePort = 5433),
                key.copy(method = withKey.copy(sshKeyPassphrase = "another")),
                key.copy(method = withKey.copy(sshKeyPassphrase = null)),
                key.copy(method = withKey.copy(trustedHostKeys = null)),
                key.copy(method = withPassword),
                key.copy(method = withPassword.copy(password = "another")),
            )
        assertEquals(digests.size, digests.map { it.digest() }.toSet().size)
    }

    // ---- shutdown -------------------------------------------------------------------------

    @Test
    fun `the shutdown hook closes every manager`() {
        startServer(listOf(host)).use { server ->
            val before: Set<Thread> = liveThreads()
            val managers: List<SshTunnelManager> =
                listOf(5432, 5433, 5434).map {
                    registry.get(tunnelKey(server, remote = SshdSocketAddress("db.internal", it)))
                }
            // Two are open, one was never used.
            val endpoints: List<SshTunnelEndpoint> = managers.take(2).map { it.endpoint() }
            assertEquals(3, registry.size)

            // What the JVM does with a shutdown hook, on this thread.
            registry.shutdownHook.run()

            managers.forEach { assertTrue(it.isClosed) }
            assertEquals(0, registry.size)
            assertEquals(2, clients.size)
            assertAllClientsStopped()
            endpoints.forEach { endpoint ->
                await("the local port ${endpoint.port} is free") { isFree(endpoint.port) }
            }
            await("the bastion has no session") { server.sshd.activeSessions.isEmpty() }
            assertNoSshClientThreads(before)
            // The process is exiting: a thread that is still running does not bring a tunnel
            // back, through a new manager or through an old one.
            assertTrue(registry.isExiting)
            val key = tunnelKey(server, remote = SshdSocketAddress("db.internal", 5432))
            assertThrows(IllegalStateException::class.java) { registry.get(key) }
            assertThrows(IllegalStateException::class.java) { managers.first().endpoint() }
            assertThrows(IllegalStateException::class.java) { managers.last().endpoint() }
            assertEquals(0, registry.size)
            assertEquals(2, clients.size)
            // Without a tunnel there is nothing to refuse.
            val direct = SshTunnelKey("db", 1, SshNoTunnelMethod, SshConnectionOptions.DEFAULT)
            assertEquals(SshTunnelEndpoint("db", 1), registry.get(direct).endpoint())
            // Running it again, as closing twice, is harmless.
            registry.shutdownHook.run()
        }
    }

    @Test
    fun `closing everything gives each manager its own time`() {
        val closed = CopyOnWriteArrayList<Int>()
        val release = CountDownLatch(1)
        val closeables: List<AutoCloseable> =
            (0..4).map { index ->
                AutoCloseable {
                    // The first one hangs; the third one fails.
                    if (index == 0) release.await()
                    if (index == 2) throw IllegalStateException("not closed")
                    closed.add(index)
                }
            }
        val startedAt: Long = System.nanoTime()
        closeInParallel(closeables, Duration.ofMillis(500))
        val waited: Duration = Duration.ofNanos(System.nanoTime() - startedAt)
        // The others are closed although one hangs and one fails, and the call returns at its
        // limit, not a millisecond before it, instead of waiting for the one that hangs.
        assertEquals(listOf(1, 3, 4), closed.sorted())
        assertTrue(waited >= Duration.ofMillis(500), waited.toString())
        assertTrue(waited < Duration.ofSeconds(10), waited.toString())
        release.countDown()
        await("the slow one is closed in the end") { closed.size == 4 }
    }

    @Test
    fun `a registry installs its shutdown hook with its first tunnel, and not before`() {
        val fresh = SshTunnelRegistry(installShutdownHook = true)
        startServer(listOf(host)).use { server ->
            // Without a tunnel there is nothing to close, and no hook.
            fresh.get(SshTunnelKey("db", 1, SshNoTunnelMethod, SshConnectionOptions.DEFAULT))
            assertFalse(Runtime.getRuntime().removeShutdownHook(fresh.shutdownHook))
            val manager: SshTunnelManager = fresh.get(tunnelKey(server))
            // The JVM knows a hook only when it was added: removing it tells, and keeps this
            // registry out of the shutdown of the test JVM.
            assertTrue(Runtime.getRuntime().removeShutdownHook(fresh.shutdownHook))
            fresh.get(tunnelKey(server, remote = SshdSocketAddress("db.internal", 5433)))
            assertFalse(Runtime.getRuntime().removeShutdownHook(fresh.shutdownHook))
            manager.close()
            fresh.closeAll()
        }
    }

    @Test
    fun `the registry of the process installs its shutdown hook with the first tunnel`() {
        startServer(listOf(host)).use { server ->
            val manager: SshTunnelManager =
                SshTunnelManager.of("db.internal", 5432, passwordMethod(server))
            try {
                assertSame(
                    manager,
                    SshTunnelManager.of("db.internal", 5432, passwordMethod(server)),
                )
                val hook: Thread = SshTunnelManager.processRegistry.shutdownHook
                // The JVM knows a hook only when it was added: removing it tells.
                val installed: Boolean = Runtime.getRuntime().removeShutdownHook(hook)
                Runtime.getRuntime().addShutdownHook(hook)
                assertTrue(installed)

                val endpoint: SshTunnelEndpoint = manager.endpoint()
                SshTunnelManager.closeAll()
                assertTrue(manager.isClosed)
                await("the local port is free") { isFree(endpoint.port) }
                assertNotEquals(
                    manager,
                    SshTunnelManager.of("db.internal", 5432, passwordMethod(server)),
                )
            } finally {
                SshTunnelManager.closeAll()
            }
        }
    }
}
