/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ssh.SshTestFixture.EchoServer
import io.airbyte.cdk.ssh.SshTestFixture.Network
import io.airbyte.cdk.ssh.SshTestFixture.PASSWORD
import io.airbyte.cdk.ssh.SshTestFixture.Server
import io.airbyte.cdk.ssh.SshTestFixture.USER
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.roundTrip
import io.airbyte.cdk.ssh.SshTestFixture.startServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LoggerContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * A connector-like process whose standard output is not read, for [SshHeldOutputTest], which runs
 * it in a JVM of its own with the log configuration of a connector.
 *
 * It opens a tunnel through an in-process bastion to an in-process "database", fills its standard
 * output until a write does not return, as a connector does that emits records nobody reads, and
 * then makes the SSH session fail in the way that its argument names. It says what happened next on
 * its standard error, one `HELD-OUTPUT name=value ...` line per fact; see [SshHeldOutputTest] for
 * the lines.
 */
internal object SshHeldOutputProgram {
    const val REPORT_PREFIX = "HELD-OUTPUT "

    /** The bastion ends the session while connections keep arriving at the local port. */
    const val CONNECTIONS_DURING_THE_GAP = "connections-during-the-gap"

    /** The connection to the bastion is reset while a tunnelled connection is writing. */
    const val RESET_WHILE_WRITING = "reset-while-writing"

    /** The bastion stops answering, and its connection stays open. */
    const val SILENT_BASTION = "silent-bastion"

    /** Logger names: one of the SSH library's, as it logs through SLF4J, and one of a connector. */
    const val LIBRARY_LOGGER = "org.apache.sshd.heldoutput.Probe"
    const val IO_LIBRARY_LOGGER = "org.apache.mina.heldoutput.Probe"
    const val CONNECTOR_LOGGER = "io.airbyte.cdk.heldoutput.Probe"

    const val LINE_BEFORE = "a line before the output is held"
    const val LINE_WHILE_HELD = "a line while the output is held"
    const val LINE_AFTER = "a line after the output is read again"

    /** How long the program waits for the tunnel to come back while its output is held. */
    private val waitWhileHeld: Duration = Duration.ofSeconds(20)

    /** The program ends itself after this long, whatever happens to the test that started it. */
    private val lifetime: Duration = Duration.ofMinutes(3)

    private fun report(fact: String) {
        synchronized(System.err) {
            System.err.println(REPORT_PREFIX + fact)
            System.err.flush()
        }
    }

    private fun daemon(name: String, block: () -> Unit): Thread =
        Thread(block, name).apply {
            isDaemon = true
            start()
        }

    private fun millisSince(startedAtNanos: Long): Long =
        (System.nanoTime() - startedAtNanos) / 1_000_000

    private fun awaitUntil(deadlineNanos: Long, condition: () -> Boolean): Boolean {
        while (!condition()) {
            if (System.nanoTime() > deadlineNanos) return false
            Thread.sleep(10)
        }
        return true
    }

    @JvmStatic
    fun main(args: Array<String>) {
        daemon("held-output-lifetime") {
            Thread.sleep(lifetime.toMillis())
            Runtime.getRuntime().halt(3)
        }
        try {
            run(args.single())
            exitProcess(0)
        } catch (e: Throwable) {
            synchronized(System.err) { e.printStackTrace(System.err) }
            report("failed=${e.javaClass.simpleName}")
            Runtime.getRuntime().halt(2)
        }
    }

    private fun run(scenario: String) {
        val context = LogManager.getContext(false) as LoggerContext
        report("configuration=${context.configuration.configurationSource.location}")
        val libraryLog: Logger = LoggerFactory.getLogger(LIBRARY_LOGGER)
        val ioLibraryLog: Logger = LoggerFactory.getLogger(IO_LIBRARY_LOGGER)
        val connectorLog: Logger = LoggerFactory.getLogger(CONNECTOR_LOGGER)

        // Keep-alive requests every 100 ms; a second without a reply ends the session.
        val options =
            SshConnectionOptions(
                sessionHeartbeatInterval = 100.milliseconds,
                globalHeartbeatInterval = 100.milliseconds,
                idleTimeout = ZERO,
            )
        val policy =
            SshTunnelReconnectPolicy(
                initialPause = Duration.ofMillis(100),
                maxPause = Duration.ofMillis(400),
                stableAfter = Duration.ZERO,
                silentAfter = Duration.ofSeconds(1),
            )
        val registry = SshTunnelRegistry(policy = policy)
        val echo = EchoServer()
        val server: Server = startServer(listOf(key("held-output-host")))
        val network = Network(server.port)
        val method = SshPasswordAuthTunnelMethod("localhost", network.port, USER, PASSWORD)
        val manager: SshTunnelManager =
            registry.get(SshTunnelKey(echo.address.hostName, echo.address.port, method, options))
        val endpoint: SshTunnelEndpoint = manager.endpoint()
        check(roundTrip(endpoint, "before") == "before") { "The tunnel does not carry data." }
        libraryLog.warn(LINE_BEFORE)
        ioLibraryLog.warn(LINE_BEFORE)
        connectorLog.warn(LINE_BEFORE)

        // Nobody reads the standard output: records are written until a write does not return.
        val written = AtomicLong()
        val stopWriting = AtomicBoolean()
        val record: String =
            "{\"type\":\"RECORD\",\"record\":{\"data\":\"" + "x".repeat(990) + "\"}}"
        val writer: Thread =
            daemon("held-output-records") {
                while (!stopWriting.get()) {
                    println(record)
                    written.incrementAndGet()
                }
            }
        var seen: Long = -1
        var unchangedSince: Long = System.nanoTime()
        while (seen < 1 || millisSince(unchangedSince) < 1_000) {
            val now: Long = written.get()
            if (now != seen) {
                seen = now
                unchangedSince = System.nanoTime()
            }
            Thread.sleep(20)
        }
        stopWriting.set(true)
        report("held-after-records=$seen")

        // A log call of a connector does not return now. One of the SSH library must.
        val connectorCall: Thread =
            daemon("held-output-connector-log") { connectorLog.warn(LINE_WHILE_HELD) }
        val libraryCalls: Thread =
            daemon("held-output-library-log") {
                libraryLog.warn(LINE_WHILE_HELD)
                ioLibraryLog.warn(LINE_WHILE_HELD)
            }
        libraryCalls.join(2_000)
        report("library-log-calls-returned=${!libraryCalls.isAlive}")
        report("connector-log-call-returned=${!connectorCall.isAlive}")

        val failedAt: Long = System.nanoTime()
        when (scenario) {
            CONNECTIONS_DURING_THE_GAP -> {
                repeat(8) { daemon("held-output-knock") { knock(endpoint) } }
                Thread.sleep(200)
                server.killSessions()
            }
            RESET_WHILE_WRITING -> {
                val flowing = AtomicLong()
                daemon("held-output-stream") { stream(endpoint, flowing) }
                val deadline: Long = System.nanoTime() + Duration.ofSeconds(10).toNanos()
                check(awaitUntil(deadline) { flowing.get() > 1_000_000 }) { "No data flows." }
                network.cutOpenConnections()
            }
            SILENT_BASTION -> network.loseOpenConnections()
            else -> throw IllegalArgumentException(scenario)
        }
        fun tunnelIsBack(): Boolean =
            server.sessions.get() >= 2 && roundTrip(endpoint, "after") == "after"
        val backWhileHeld: Boolean =
            awaitUntil(System.nanoTime() + waitWhileHeld.toNanos()) { tunnelIsBack() }
        report("re-established-while-held=$backWhileHeld millis=${millisSince(failedAt)}")
        report("connector-log-call-returned-while-held=${!connectorCall.isAlive}")
        report("sessions=${server.sessions.get()}")

        // The test reads the standard output from here on.
        report("release")
        val releasedAt: Long = System.nanoTime()
        val untilAfterRelease: Long = releasedAt + Duration.ofSeconds(30).toNanos()
        val flushed: Boolean =
            awaitUntil(untilAfterRelease) { !writer.isAlive && !connectorCall.isAlive }
        report("output-read-again=$flushed")
        val backAfterRelease: Boolean = awaitUntil(untilAfterRelease) { tunnelIsBack() }
        report("re-established-after-release=$backAfterRelease millis=${millisSince(failedAt)}")
        libraryLog.warn(LINE_AFTER)
        ioLibraryLog.warn(LINE_AFTER)
        connectorLog.warn(LINE_AFTER)
        registry.closeAll()
        network.close()
        server.close()
        echo.close()
        report("done")
    }

    /** Connects to [endpoint] again and again, as a connection pool does that lost its tunnel. */
    private fun knock(endpoint: SshTunnelEndpoint) {
        while (true) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 200)
                    socket.soTimeout = 200
                    socket.getOutputStream().write(1)
                    socket.getInputStream().read()
                }
            } catch (_: IOException) {
                // Refused, reset or silent: the next connection is tried at once.
            }
            Thread.sleep(1)
        }
    }

    /** Writes to [endpoint] without a pause and reads what comes back, until either fails. */
    private fun stream(endpoint: SshTunnelEndpoint, flowing: AtomicLong) {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 5_000)
                daemon("held-output-stream-read") {
                    try {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read: Int = socket.getInputStream().read(buffer)
                            if (read < 0) break
                            flowing.addAndGet(read.toLong())
                        }
                    } catch (_: IOException) {
                        // The connection ended with the tunnel.
                    }
                }
                val chunk = ByteArray(64 * 1024) { 7 }
                while (true) {
                    socket.getOutputStream().write(chunk)
                }
            }
        } catch (_: IOException) {
            // The connection ended with the tunnel.
        }
    }
}
