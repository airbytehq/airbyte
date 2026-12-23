/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import io.airbyte.cdk.security.certs.JdkKeyReader
import io.airbyte.cdk.security.certs.LoopbackTls
import io.airbyte.cdk.security.certs.TestIdentity
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/** How the probing TLS client of a fixture test verifies the server. */
internal enum class Verification {
    /** Encrypts and accepts any certificate. */
    NONE,

    /** Verifies the certificate chain against the trusted CA. */
    CHAIN,

    /** Verifies the chain, and the certificate against the name the client connects to. */
    CHAIN_AND_HOST,
}

/**
 * The client side of a TLS handshake with the JDK, on a socket that a database protocol already
 * prepared for it. It records what the server presented and whether the server asked for a client
 * certificate.
 */
internal class TlsProbe(
    private val verification: Verification,
    trustedCaPem: String?,
    private val client: TestIdentity? = null,
) {
    var clientCertificateRequested: Boolean = false
        private set

    private var presented: List<X509Certificate> = emptyList()

    private val trustManagers: Array<TrustManager> =
        if (verification == Verification.NONE) {
            arrayOf(AcceptAny())
        } else {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            LoopbackTls.certificates(trustedCaPem!!).forEachIndexed { index, certificate ->
                store.setCertificateEntry("authority-$index", certificate)
            }
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(store) }
                .trustManagers
        }

    /**
     * Handshakes over [socket] as a client that connects to [serverName].
     *
     * @throws javax.net.ssl.SSLException when the client refuses the server.
     */
    fun handshake(socket: Socket, serverName: String): SSLSocket {
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(RecordingKeyManager()), trustManagers, null)
        val tls =
            context.socketFactory.createSocket(socket, serverName, socket.port, true) as SSLSocket
        if (verification == Verification.CHAIN_AND_HOST) {
            tls.sslParameters =
                tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        }
        tls.startHandshake()
        presented = tls.session.peerCertificates.map { it as X509Certificate }
        return tls
    }

    /** The certificate of the server, from the last handshake that the client accepted. */
    val serverCertificate: X509Certificate
        get() = presented.first()

    private inner class RecordingKeyManager : X509ExtendedKeyManager() {
        private val key: PrivateKey? = client?.let { JdkKeyReader.read(it.keyPem()) }
        private val chain: Array<X509Certificate>? = client?.let {
            LoopbackTls.certificates(it.chainPem).toTypedArray()
        }

        override fun chooseClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ): String? {
            clientCertificateRequested = true
            return if (client == null) null else ALIAS
        }

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = chain

        override fun getPrivateKey(alias: String?): PrivateKey? = key

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) =
            if (client == null) null else arrayOf(ALIAS)

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null

        override fun chooseServerAlias(
            keyType: String?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ) = null
    }

    private class AcceptAny : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            socket: Socket?,
        ) {}

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            socket: Socket?,
        ) {}

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            engine: SSLEngine?,
        ) {}

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
            engine: SSLEngine?,
        ) {}

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val ALIAS = "client"
    }
}
