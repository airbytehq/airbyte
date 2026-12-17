/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.mssql

import io.airbyte.cdk.security.fixtures.TlsProbe
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress

/**
 * The first packets of the TDS protocol, enough to see what a SQL Server does with a new
 * connection: how it answers the encryption option of the PRELOGIN packet, and which certificate it
 * presents in the TLS handshake that follows inside PRELOGIN packets.
 */
internal class TdsWire(private val host: String, private val port: Int) {
    /**
     * Sends a PRELOGIN packet with the encryption option [client] and returns the option of the
     * answer.
     */
    fun encryptionAnswer(client: Int): Int = connect().use { preLogin(it, client) }

    /**
     * Asks for encryption and handshakes with [probe].
     *
     * @throws javax.net.ssl.SSLException when the client refuses the server.
     */
    fun handshake(probe: TlsProbe, serverName: String = host) {
        connect().use { socket ->
            val answer = preLogin(socket, ENCRYPT_ON)
            check(answer == ENCRYPT_ON || answer == ENCRYPT_REQUIRED) {
                "Unexpected answer $answer"
            }
            val framed = PreLoginFramedSocket(socket)
            probe.handshake(framed, serverName).use { framed.endHandshake() }
        }
    }

    private fun connect(): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), TIMEOUT_MILLIS)
        socket.soTimeout = TIMEOUT_MILLIS
        return socket
    }

    /**
     * The payload is a list of options (token, offset, length), a terminator and the option values.
     */
    private fun preLogin(socket: Socket, encryption: Int): Int {
        val options =
            listOf(
                OPTION_VERSION to ByteArray(VERSION_LENGTH),
                OPTION_ENCRYPTION to byteArrayOf(encryption.toByte()),
                OPTION_INSTANCE to ByteArray(1),
                OPTION_THREAD to ByteArray(Int.SIZE_BYTES),
                OPTION_MARS to ByteArray(1),
            )
        val index = ByteArrayOutputStream()
        val values = ByteArrayOutputStream()
        val firstValue = options.size * OPTION_ENTRY_LENGTH + 1
        for ((token, value) in options) {
            DataOutputStream(index).apply {
                writeByte(token)
                writeShort(firstValue + values.size())
                writeShort(value.size)
            }
            values.write(value)
        }
        index.write(OPTION_TERMINATOR)
        writePacket(socket.getOutputStream(), index.toByteArray() + values.toByteArray())

        val answer = readPacket(socket.getInputStream())
        var entry = 0
        while (answer[entry].toInt() and BYTE != OPTION_TERMINATOR) {
            val offset = unsignedShort(answer, entry + 1)
            if (answer[entry].toInt() == OPTION_ENCRYPTION) return answer[offset].toInt()
            entry += OPTION_ENTRY_LENGTH
        }
        throw IllegalStateException("The answer has no encryption option")
    }

    /**
     * A socket for the TLS handshake of a TDS connection: until [endHandshake], what the TLS client
     * writes travels as the payload of PRELOGIN packets and what it reads is the payload of the
     * packets of the server. A flight of the client is sent as one packet when the client turns to
     * read the answer.
     */
    private class PreLoginFramedSocket(private val socket: Socket) : Socket() {
        private var framing = true
        private val pending = ByteArrayOutputStream()
        private var unread = 0

        fun endHandshake() {
            sendPending()
            framing = false
        }

        private fun sendPending() {
            if (pending.size() > 0) {
                writePacket(socket.getOutputStream(), pending.toByteArray())
                pending.reset()
            }
        }

        private val input =
            object : InputStream() {
                override fun read(): Int {
                    val one = ByteArray(1)
                    return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val source = socket.getInputStream()
                    if (!framing) return source.read(buffer, offset, length)
                    if (unread == 0) {
                        sendPending()
                        unread = readHeader(source) - HEADER_LENGTH
                    }
                    val count = source.read(buffer, offset, minOf(length, unread))
                    if (count > 0) unread -= count
                    return count
                }
            }

        private val output =
            object : OutputStream() {
                override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

                override fun write(buffer: ByteArray, offset: Int, length: Int) {
                    if (framing) pending.write(buffer, offset, length)
                    else socket.getOutputStream().write(buffer, offset, length)
                }

                override fun flush() {
                    if (!framing) socket.getOutputStream().flush()
                }
            }

        override fun getInputStream(): InputStream = input

        override fun getOutputStream(): OutputStream = output

        override fun isConnected(): Boolean = socket.isConnected

        override fun isClosed(): Boolean = socket.isClosed

        override fun isBound(): Boolean = socket.isBound

        override fun isInputShutdown(): Boolean = socket.isInputShutdown

        override fun isOutputShutdown(): Boolean = socket.isOutputShutdown

        override fun getInetAddress(): InetAddress? = socket.inetAddress

        override fun getLocalAddress(): InetAddress = socket.localAddress

        override fun getPort(): Int = socket.port

        override fun getLocalPort(): Int = socket.localPort

        override fun getRemoteSocketAddress(): SocketAddress? = socket.remoteSocketAddress

        override fun getLocalSocketAddress(): SocketAddress? = socket.localSocketAddress

        override fun getSoTimeout(): Int = socket.soTimeout

        override fun setSoTimeout(timeout: Int) {
            socket.soTimeout = timeout
        }

        override fun shutdownInput() = socket.shutdownInput()

        override fun shutdownOutput() = socket.shutdownOutput()

        override fun close() = socket.close()
    }

    companion object {
        /** Values of the encryption option. */
        const val ENCRYPT_OFF = 0
        const val ENCRYPT_ON = 1
        const val ENCRYPT_NOT_SUPPORTED = 2
        const val ENCRYPT_REQUIRED = 3

        private const val TIMEOUT_MILLIS = 20_000
        private const val BYTE = 0xff
        private const val HEADER_LENGTH = 8
        private const val MAX_PAYLOAD = 4096 - HEADER_LENGTH
        private const val PACKET_PRELOGIN = 0x12
        private const val STATUS_LAST = 1
        private const val OPTION_VERSION = 0
        private const val OPTION_ENCRYPTION = 1
        private const val OPTION_INSTANCE = 2
        private const val OPTION_THREAD = 3
        private const val OPTION_MARS = 4
        private const val OPTION_TERMINATOR = 0xff
        private const val OPTION_ENTRY_LENGTH = 5
        private const val VERSION_LENGTH = 6

        /** Header: type, status, length with the header, channel, packet number, window. */
        private fun writePacket(output: OutputStream, payload: ByteArray) {
            val out = DataOutputStream(output)
            var offset = 0
            var number = 1
            do {
                val length = minOf(MAX_PAYLOAD, payload.size - offset)
                val last = offset + length == payload.size
                out.writeByte(PACKET_PRELOGIN)
                out.writeByte(if (last) STATUS_LAST else 0)
                out.writeShort(length + HEADER_LENGTH)
                out.writeShort(0)
                out.writeByte(number++)
                out.writeByte(0)
                out.write(payload, offset, length)
                offset += length
            } while (offset < payload.size)
            out.flush()
        }

        /** Reads a header and returns the length of the packet, header included. */
        private fun readHeader(input: InputStream): Int {
            val header = ByteArray(HEADER_LENGTH).also { DataInputStream(input).readFully(it) }
            return unsignedShort(header, 2)
        }

        private fun readPacket(input: InputStream): ByteArray =
            ByteArray(readHeader(input) - HEADER_LENGTH).also {
                DataInputStream(input).readFully(it)
            }

        private fun unsignedShort(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and BYTE) shl 8) or (bytes[offset + 1].toInt() and BYTE)
    }
}
