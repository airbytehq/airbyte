/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.postgres

import io.airbyte.cdk.security.fixtures.TlsProbe
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The first messages of the PostgreSQL protocol, enough to see what a server does with a new
 * connection: whether it takes TLS, and how it answers the start-up message.
 */
internal class PostgresWire(private val host: String, private val port: Int) {
    /** The first answer of the server to a start-up message. */
    data class Reply(
        /** `R` for an authentication message, `E` for an error. */
        val type: Char,
        /** The authentication code: 0 is "ok", 10 asks for a SCRAM exchange. */
        val authentication: Int?,
        /** The text of an error. */
        val error: String?,
    )

    /** True when the server answers the request for TLS with "yes". */
    fun serverTakesTls(): Boolean = connect().use { requestTls(it) }

    /** Sends the start-up message without TLS. */
    fun startPlain(user: String, database: String): Reply =
        connect().use { startUp(it.getInputStream(), it.getOutputStream(), user, database) }

    /**
     * Requests TLS, handshakes with [probe] and sends the start-up message inside the session.
     *
     * @throws javax.net.ssl.SSLException when one side refuses the other during the handshake.
     */
    fun startTls(
        probe: TlsProbe,
        user: String,
        database: String,
        serverName: String = host,
    ): Reply =
        connect().use { socket ->
            check(requestTls(socket)) { "The server does not take TLS" }
            probe.handshake(socket, serverName).use {
                startUp(it.inputStream, it.outputStream, user, database)
            }
        }

    private fun connect(): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), TIMEOUT_MILLIS)
        socket.soTimeout = TIMEOUT_MILLIS
        return socket
    }

    /** `SSLRequest`: length 8 and the request code; the server answers with one byte. */
    private fun requestTls(socket: Socket): Boolean {
        val out = DataOutputStream(socket.getOutputStream())
        out.writeInt(SSL_REQUEST_LENGTH)
        out.writeInt(SSL_REQUEST_CODE)
        out.flush()
        return when (val answer = socket.getInputStream().read()) {
            'S'.code -> true
            'N'.code -> false
            else -> throw IllegalStateException("Unexpected answer $answer to the TLS request")
        }
    }

    private fun startUp(
        input: InputStream,
        output: OutputStream,
        user: String,
        database: String,
    ): Reply {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).apply {
            writeInt(PROTOCOL_VERSION)
            for (text in listOf("user", user, "database", database)) {
                write(text.toByteArray(Charsets.UTF_8))
                writeByte(0)
            }
            writeByte(0)
        }
        DataOutputStream(output).apply {
            writeInt(body.size() + Int.SIZE_BYTES)
            write(body.toByteArray())
            flush()
        }
        val reply = DataInputStream(input)
        val type = reply.readUnsignedByte().toChar()
        val content = ByteArray(reply.readInt() - Int.SIZE_BYTES).also(reply::readFully)
        return when (type) {
            'R' -> Reply(type, DataInputStream(content.inputStream()).readInt(), null)
            'E' -> Reply(type, null, errorText(content))
            else -> throw IllegalStateException("Unexpected message type $type")
        }
    }

    /** An error is a list of fields: one byte for the kind, then text that a zero byte ends. */
    private fun errorText(content: ByteArray): String {
        var index = 0
        while (index < content.size && content[index] != 0.toByte()) {
            val kind = content[index].toInt().toChar()
            val end = (index + 1 until content.size).first { content[it] == 0.toByte() }
            if (kind == 'M') return String(content, index + 1, end - index - 1, Charsets.UTF_8)
            index = end + 1
        }
        throw IllegalStateException("The error has no message field")
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000
        const val SSL_REQUEST_LENGTH = 8
        const val SSL_REQUEST_CODE = 80877103
        const val PROTOCOL_VERSION = 196608
    }
}
