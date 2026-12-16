/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.SshTunnelConfiguration
import io.airbyte.cdk.ssh.SshTestFixture.EchoServer
import io.airbyte.cdk.ssh.SshTestFixture.LogCapture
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPair
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.core.CoreModuleProperties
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

    /** Three attempts with short pauses, and no connection counts as short-lived. */
    private val quickPolicy =
        SshTunnelReconnectPolicy(
            maxAttempts = 3,
            initialPause = Duration.ofMillis(20),
            maxPause = Duration.ofMillis(40),
            stableAfter = Duration.ZERO,
        )
    private val registry = SshTunnelRegistry(reconnectPolicy = quickPolicy) { clients.add(it) }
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
                    // Closing a session closes the tunnel that it shares.
                    second.close()
                    assertTrue(manager.isClosed)
                    await("the local port is free") { isFree(endpoint.port) }
                    first.close()
                } finally {
                    first.close()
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
        assertEquals(emptyList<String>(), sshThreadsSince(before))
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

            // The manager is not closed: the next call tries again, and fails the same way.
            assertFalse(manager.isClosed)
            assertThrows(ConfigErrorException::class.java) { manager.endpoint() }
            assertEquals(2, clients.size)
            assertAllClientsStopped()
            // Once the bastion presents the trusted key, the same manager opens the tunnel.
            server.hostKeys = listOf(host)
            assertTrue(manager.endpoint().port > 0)
            assertEquals(3, clients.size)
            assertTrue(clients.last().isStarted)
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
        val failure: RuntimeException =
            assertThrows(RuntimeException::class.java) { registry.get(key).endpoint() }
        assertFalse(failure is ConfigErrorException, failure.toString())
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
    fun `a bastion that comes back later is found by the next request for the endpoint`() {
        EchoServer().use { echo ->
            val server: Server = startServer(listOf(host))
            val bastionPort: Int = server.port
            LogCapture().use { logs ->
                val manager: SshTunnelManager = registry.get(tunnelKey(server, echo.address))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                assertEquals("ping", roundTrip(endpoint))

                server.close()
                await("the background reconnect gave up") {
                    logs.warnings().any { it.contains("The SSH tunnel on $endpoint is down") }
                }
                assertAllClientsStopped()
                assertNull(roundTrip(endpoint))
                await("the local port is free") { isFree(endpoint.port) }

                startServer(listOf(host), port = bastionPort).use {
                    assertEquals(endpoint, manager.endpoint())
                    assertEquals("ping", roundTrip(endpoint))
                }
            }
        }
    }

    @Test
    fun `a bastion that stays away is reported after a bounded number of attempts`() {
        val server: Server = startServer(listOf(host))
        LogCapture().use { logs ->
            val manager: SshTunnelManager = registry.get(tunnelKey(server))
            val endpoint: SshTunnelEndpoint = manager.endpoint()
            val bastion = "localhost:${server.port}"
            server.close()

            val startedAt: Long = System.nanoTime()
            lateinit var failure: TransientErrorException
            await("the lost tunnel is reported") {
                // Until the client notices that the session is gone, the endpoint is returned.
                try {
                    manager.endpoint()
                    false
                } catch (e: TransientErrorException) {
                    failure = e
                    true
                }
            }
            val waited: Duration = Duration.ofNanos(System.nanoTime() - startedAt)
            assertTrue(
                failure.message!!.startsWith(
                    "The SSH tunnel through the bastion $bastion was lost and could not be " +
                        "re-established: 3 attempts in ",
                ),
                failure.message,
            )
            assertTrue(
                failure.message!!.contains("Last failure: ConnectException"),
                failure.message,
            )
            assertTrue(waited < Duration.ofSeconds(20), waited.toString())

            // Bounded: three attempts by the background reconnect or by this caller, whichever
            // noticed first, and three more when this caller only came after the other gave up.
            val attempts: List<String> =
                logs.warnings().filter { it.contains("to re-establish the SSH tunnel through") }
            assertTrue(attempts.size in 3..6, attempts.toString())
            assertTrue(attempts.all { it.contains(" of 3 ") }, attempts.toString())
            assertTrue(clients.size in 4..7, clients.toString())
            assertAllClientsStopped()
            await("the local port is free") { isFree(endpoint.port) }
            // The manager is not closed, and says the same when it is asked again.
            assertFalse(manager.isClosed)
            assertThrows(TransientErrorException::class.java) { manager.endpoint() }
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
                lateinit var refused: ConfigErrorException
                await("the changed host key is refused") {
                    try {
                        manager.endpoint()
                        false
                    } catch (e: ConfigErrorException) {
                        refused = e
                        true
                    }
                }
                assertEquals(
                    "The SSH bastion is not trusted: the host key is not one of the trusted " +
                        "host keys. It presented the host key ssh-ed25519 " +
                        "${fingerprint(otherHost)}. Expected one of the Trusted Host Keys " +
                        "(ssh-ed25519 ${fingerprint(host)}).",
                    refused.message,
                )
                // Nothing is forwarded to a bastion that is not trusted, on this or another port.
                assertNull(roundTrip(endpoint))
                assertAllClientsStopped()
                await("the local port is free") { isFree(endpoint.port) }
                assertThrows(ConfigErrorException::class.java) { manager.endpoint() }

                // The trusted bastion is back: same manager, same port.
                server.hostKeys = listOf(host)
                assertEquals(endpoint, manager.endpoint())
                assertEquals("ping", roundTrip(endpoint))
            }
        }
    }

    @Test
    fun `a local port that something else took is an error, and the tunnel does not move`() {
        EchoServer().use { echo ->
            val server: Server = startServer(listOf(host))
            val bastionPort: Int = server.port
            LogCapture().use { logs ->
                val manager: SshTunnelManager = registry.get(tunnelKey(server, echo.address))
                val endpoint: SshTunnelEndpoint = manager.endpoint()
                server.close()
                await("the background reconnect gave up") {
                    logs.warnings().any { it.contains("The SSH tunnel on $endpoint is down") }
                }
                await("the local port is free") { isFree(endpoint.port) }

                ServerSocket(endpoint.port, 1, InetAddress.getLoopbackAddress()).use {
                    startServer(listOf(host), port = bastionPort).use { bastion ->
                        val failure: TransientErrorException =
                            assertThrows(TransientErrorException::class.java) {
                                manager.endpoint()
                            }
                        assertEquals(
                            "The SSH tunnel through the bastion localhost:$bastionPort was " +
                                "lost, and it cannot be re-established on its local port " +
                                "${endpoint.port}: the port is now in use by something else. " +
                                "The database connections of this run point at that port, so " +
                                "the tunnel does not move to another one. Run the sync again.",
                            failure.message,
                        )
                        // It got as far as the login, once: this failure is not retried.
                        assertEquals(1, bastion.sessions.get())
                        assertAllClientsStopped()
                    }
                }
                // The port is free again and so is the way back.
                startServer(listOf(host), port = bastionPort).use {
                    assertEquals(endpoint, manager.endpoint())
                    assertEquals("ping", roundTrip(endpoint))
                }
            }
        }
    }

    @Test
    fun `a session that is lost again and again is not re-established in a loop`() {
        val policy =
            SshTunnelReconnectPolicy(
                maxAttempts = 2,
                initialPause = Duration.ofMillis(10),
                maxPause = Duration.ofMillis(10),
                stableAfter = Duration.ofHours(1),
            )
        val flapping = SshTunnelRegistry(reconnectPolicy = policy) { clients.add(it) }
        EchoServer().use { echo ->
            startServer(listOf(host)).use { server ->
                LogCapture().use { logs ->
                    val manager: SshTunnelManager = flapping.get(tunnelKey(server, echo.address))
                    try {
                        val endpoint: SshTunnelEndpoint = manager.endpoint()
                        // Two short-lived sessions in a row are followed by a reconnect.
                        for (sessions in 2..3) {
                            server.killSessions()
                            await("session $sessions carries data") {
                                server.sessions.get() == sessions && roundTrip(endpoint) == "ping"
                            }
                        }
                        // The third one is not.
                        server.killSessions()
                        await("the background reconnect stopped") {
                            logs.warnings().any {
                                it.contains("The SSH tunnel on $endpoint keeps losing")
                            }
                        }
                        assertEquals(3, server.sessions.get())
                        await("the local port is free") { isFree(endpoint.port) }
                        // A request for the endpoint still re-establishes it.
                        assertEquals(endpoint, manager.endpoint())
                        assertEquals("ping", roundTrip(endpoint))
                        assertEquals(4, server.sessions.get())
                    } finally {
                        flapping.closeAll()
                    }
                }
            }
        }
    }

    @Test
    fun `the pauses between reconnect attempts double up to the maximum`() {
        val policy = SshTunnelReconnectPolicy.DEFAULT
        assertEquals(6, policy.maxAttempts)
        assertEquals(
            listOf(0L, 1L, 2L, 4L, 8L, 16L, 16L),
            (1..7).map { policy.pauseBefore(it).toSeconds() },
        )
        assertEquals(Duration.ZERO, policy.pauseBefore(0))
        assertThrows(IllegalArgumentException::class.java) {
            SshTunnelReconnectPolicy(maxAttempts = 0)
        }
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
            // Running it again, as closing twice, is harmless.
            registry.shutdownHook.run()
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
