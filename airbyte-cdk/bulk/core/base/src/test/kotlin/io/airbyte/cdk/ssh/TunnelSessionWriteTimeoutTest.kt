/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Stops reading a forwarded socket while the remote end keeps sending, as a connector does with a
 * streaming result set while it waits for the destination.
 */
class TunnelSessionWriteTimeoutTest {
    private lateinit var firehose: ServerSocket
    private lateinit var sshServer: SshServer

    @BeforeEach
    fun setUp() {
        firehose = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true, name = "firehose-acceptor") { acceptFirehoseClients() }
        sshServer =
            SshServer.setUpDefaultServer().apply {
                host = LOOPBACK
                port = 0
                keyPairProvider = SimpleGeneratorHostKeyProvider()
                passwordAuthenticator = PasswordAuthenticator { user, password, _ ->
                    user == USER && password == PASSWORD
                }
                forwardingFilter = AcceptAllForwardingFilter.INSTANCE
                start()
            }
    }

    @AfterEach
    fun tearDown() {
        sshServer.stop(true)
        firehose.close()
    }

    @Test
    fun testForwardSurvivesPauseByDefault() {
        val options = SshConnectionOptions.fromAdditionalProperties(emptyMap())
        assertEquals(ZERO, options.localForwardWriteTimeout)
        assertEquals(AFTER_PAUSE, bytesReadAfterPause(options))
    }

    @Test
    fun testConfiguredWriteTimeoutClosesForward() {
        val options =
            SshConnectionOptions.fromAdditionalProperties(
                mapOf("local_forward_write_timeout" to 1_000),
            )
        assertEquals(1.seconds, options.localForwardWriteTimeout)
        // Only what the sockets had buffered when MINA closed the forward is left to read.
        val bytesRead: Long = bytesReadAfterPause(options)
        assertTrue(bytesRead < AFTER_PAUSE, "read $bytesRead bytes after the pause")
    }

    @Test
    fun testMinaWriteTimeoutSeconds() {
        assertEquals(0, minaWriteTimeoutSeconds(ZERO))
        assertEquals(0, minaWriteTimeoutSeconds((-5).seconds))
        assertEquals(0, minaWriteTimeoutSeconds(Duration.INFINITE))
        assertEquals(1, minaWriteTimeoutSeconds(1.milliseconds))
        assertEquals(60, minaWriteTimeoutSeconds(1.minutes))
        assertEquals(61, minaWriteTimeoutSeconds(60_001.milliseconds))
        assertEquals(Int.MAX_VALUE, minaWriteTimeoutSeconds((365L * 100 * 24 * 3_600).seconds))
    }

    /** Reads from the tunnel, pauses for longer than 1 second, and counts what can be read next. */
    private fun bytesReadAfterPause(options: SshConnectionOptions): Long =
        createTunnelSession(
                SshdSocketAddress(LOOPBACK, firehose.localPort),
                SshPasswordAuthTunnelMethod(LOOPBACK, sshServer.port, USER, PASSWORD),
                options,
            )
            .use { tunnel ->
                Socket().use { socket ->
                    socket.receiveBufferSize = 64 * 1024
                    socket.connect(tunnel.address)
                    socket.soTimeout = 30_000
                    val input: InputStream = socket.getInputStream()
                    assertEquals(BEFORE_PAUSE, input.readUpTo(BEFORE_PAUSE))
                    Thread.sleep(PAUSE.inWholeMilliseconds)
                    input.readUpTo(AFTER_PAUSE)
                }
            }

    /** Writes to every client until it goes away. */
    private fun acceptFirehoseClients() {
        while (!firehose.isClosed) {
            val client: Socket =
                try {
                    firehose.accept()
                } catch (_: IOException) {
                    return
                }
            thread(isDaemon = true, name = "firehose-writer") {
                val chunk = ByteArray(64 * 1024) { it.toByte() }
                client.use {
                    try {
                        while (true) it.getOutputStream().write(chunk)
                    } catch (_: IOException) {}
                }
            }
        }
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        const val USER = "tunnel-user"
        const val PASSWORD = "tunnel-password"
        const val BEFORE_PAUSE: Long = 1L shl 20
        /** Much more than the forward can buffer while the reader pauses. */
        const val AFTER_PAUSE: Long = 32L shl 20
        val PAUSE: Duration = 5.seconds

        /** Reads up to [max] bytes; stops early at the end of the stream or on a reset. */
        fun InputStream.readUpTo(max: Long): Long {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            try {
                while (total < max) {
                    val n: Int = read(buffer, 0, minOf(buffer.size.toLong(), max - total).toInt())
                    if (n < 0) break
                    total += n
                }
            } catch (_: IOException) {}
            return total
        }
    }
}
