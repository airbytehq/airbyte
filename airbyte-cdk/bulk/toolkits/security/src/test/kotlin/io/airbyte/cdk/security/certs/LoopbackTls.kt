/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** A TLS server and client of the JDK that talk over the loopback interface. */
internal object LoopbackTls {
    class Result(
        val protocol: String,
        /** What the client received from the server. */
        val serverChain: List<X509Certificate>,
        /** What the server received from the client; empty when it asked for nothing. */
        val clientChain: List<X509Certificate>,
    )

    fun certificates(pem: String): List<X509Certificate> =
        CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII)))
            .map { it as X509Certificate }

    fun trustStore(vararg authorities: TestCertificateAuthority): KeyStore {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        authorities.forEachIndexed { index, authority ->
            store.setCertificateEntry("authority-$index", authority.certificate)
        }
        return store
    }

    /**
     * Runs one handshake and one byte in each direction.
     *
     * @param serverName the name the client connects to and checks the certificate against.
     * @param clientTrust what the client trusts.
     * @param client the identity the client presents; the server then requires one and verifies it
     *   against [serverTrust].
     * @throws javax.net.ssl.SSLException when either side refuses the other.
     */
    fun handshake(
        server: TestIdentity,
        serverName: String,
        clientTrust: KeyStore,
        client: TestIdentity? = null,
        serverTrust: KeyStore? = null,
        protocol: String = "TLSv1.3",
    ): Result {
        val serverContext = context(server, serverTrust)
        val clientContext = context(client, clientTrust)
        val loopback = InetAddress.getLoopbackAddress()
        (serverContext.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket)
            .use { listener ->
                listener.needClientAuth = client != null
                listener.enabledProtocols = arrayOf(protocol)
                listener.soTimeout = TIMEOUT_MILLIS
                val accepted = CompletableFuture.supplyAsync {
                    (listener.accept() as SSLSocket).use { socket ->
                        socket.soTimeout = TIMEOUT_MILLIS
                        socket.startHandshake()
                        check(socket.inputStream.read() == PING) { "Unexpected byte" }
                        socket.outputStream.write(PONG)
                        socket.outputStream.flush()
                        if (client == null) emptyList()
                        else socket.session.peerCertificates.map { it as X509Certificate }
                    }
                }
                // The client closes its side before the result of the server is read: the server
                // ends its side of the session only after the client did.
                val (negotiated, serverChain) =
                    Socket(loopback, listener.localPort).use { plain ->
                        plain.soTimeout = TIMEOUT_MILLIS
                        // The host of the layered socket is the name the JDK checks the
                        // certificate against.
                        val socket =
                            clientContext.socketFactory.createSocket(
                                plain,
                                serverName,
                                listener.localPort,
                                true,
                            ) as SSLSocket
                        socket.use {
                            it.enabledProtocols = arrayOf(protocol)
                            it.sslParameters =
                                it.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                            it.startHandshake()
                            it.outputStream.write(PING)
                            it.outputStream.flush()
                            check(it.inputStream.read() == PONG) { "Unexpected byte" }
                            it.session.protocol to
                                it.session.peerCertificates.map { c -> c as X509Certificate }
                        }
                    }
                return Result(
                    negotiated,
                    serverChain,
                    accepted.get(TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS),
                )
            }
    }

    private fun context(identity: TestIdentity?, trust: KeyStore?): SSLContext {
        val keyManagers = identity?.let {
            val password = CharArray(0)
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            store.setKeyEntry(
                "identity",
                JdkKeyReader.read(it.keyPem()),
                password,
                certificates(it.chainPem).toTypedArray(),
            )
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                .apply { init(store, password) }
                .keyManagers
        }
        val trustManagers = trust?.let {
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(it) }
                .trustManagers
        }
        // Without a trust store the context gets an empty one, never the default of the JVM.
        return SSLContext.getInstance("TLS").apply {
            init(keyManagers, trustManagers ?: emptyTrust(), null)
        }
    }

    private fun emptyTrust() =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }) }
            .trustManagers

    private const val TIMEOUT_MILLIS = 10_000
    private const val PING = 1
    private const val PONG = 2
}
