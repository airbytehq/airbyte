/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.material.certs.KeyAlgorithm
import io.airbyte.cdk.security.material.certs.KeyFormat
import io.airbyte.cdk.security.material.certs.TestCertificateAuthority
import io.airbyte.cdk.security.material.certs.TestIdentity
import io.airbyte.cdk.security.pem.PemTestSupport
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * The files of the toolkit in the hands of a consumer: the JDK opens them the way a driver does and
 * uses them for TLS connections to a server on the loopback interface.
 */
class TlsHandshakeTest {
    @TempDir lateinit var parent: Path
    private lateinit var files: PrivateMaterialFiles

    @BeforeEach
    fun createFiles() {
        files = MaterialTestSupport.files(parent)
    }

    @AfterEach
    fun removeFiles() {
        MaterialTestSupport.dispose(files)
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `a PKCS12 trust file verifies the server`(algorithm: KeyAlgorithm) {
        val authority = TestCertificateAuthority("Server CA", algorithm)
        val server = authority.server(DNS_NAMES, IP_ADDRESSES, algorithm = algorithm)
        val trust = TrustMaterial.fromPem(authority.certificatePem, "CA certificate")

        val client = clientContext(trustStore(trust.toKeyStoreFile(files)))
        assertEquals(NO_CLIENT_CERTIFICATE, connect(serverContext(server), client))
    }

    @Test
    fun `a PEM trust file verifies the server`() {
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")
        val certificates = MaterialTestSupport.readCertificates(trust.toPemFile(files))

        val client = clientContext(trustStore(certificates))
        assertEquals(NO_CLIENT_CERTIFICATE, connect(serverContext(SERVER), client))
    }

    @Test
    fun `a bundle trusts the servers of each of its authorities`() {
        val other = TestCertificateAuthority("Other CA")
        val bundle = other.certificatePem + AUTHORITY.certificatePem
        val trust = TrustMaterial.fromPem(bundle, "CA certificate")
        val client = clientContext(trustStore(trust.toKeyStoreFile(files)))

        assertEquals(NO_CLIENT_CERTIFICATE, connect(serverContext(SERVER), client))
        val otherServer = other.server(DNS_NAMES, IP_ADDRESSES)
        assertEquals(NO_CLIENT_CERTIFICATE, connect(serverContext(otherServer), client))
    }

    @Test
    fun `a server of another authority is refused`() {
        val other = TestCertificateAuthority("Other CA")
        val trust = TrustMaterial.fromPem(other.certificatePem, "CA certificate")
        val client = clientContext(trustStore(trust.toKeyStoreFile(files)))

        assertThrows<IOException> { connect(serverContext(SERVER), client) }
    }

    @Test
    fun `a server certificate for another host name is refused`() {
        val wrongHost = AUTHORITY.server(listOf("other.invalid"))
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")
        val client = clientContext(trustStore(trust.toKeyStoreFile(files)))

        assertThrows<IOException> { connect(serverContext(wrongHost), client) }
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `a client identity file authenticates the client`(algorithm: KeyAlgorithm) {
        val client = AUTHORITY.client("client-$algorithm", algorithm)
        // One format per algorithm, to connect with keys that were read in each way.
        val (format, passphrase) =
            when (algorithm) {
                KeyAlgorithm.RSA_2048 -> KeyFormat.LEGACY_ENCRYPTED to "key passphrase"
                KeyAlgorithm.EC_P256 -> KeyFormat.SEC1 to null
                KeyAlgorithm.ED25519 -> KeyFormat.PKCS8_ENCRYPTED to "key passphrase"
            }
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                "Client certificate",
                client.keyPem(format, passphrase),
                "Client key",
                passphrase?.toCharArray(),
                "Client key password",
            )
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")

        val context =
            clientContext(
                trustStore(trust.toKeyStoreFile(files)),
                identity.toKeyStoreFile(alias = "user", files = files),
            )
        val seen = connect(serverContext(SERVER, clientAuthority = AUTHORITY), context)
        assertEquals("CN=client-$algorithm", seen)
    }

    @Test
    fun `the client sends the whole chain of its identity`() {
        val issuing = AUTHORITY.intermediate("Issuing CA")
        val client = issuing.client("chained-client")
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                "Client certificate",
                client.keyPem(),
                "Client key",
            )
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")
        val context =
            clientContext(
                trustStore(trust.toKeyStoreFile(files)),
                identity.toKeyStoreFile(files = files),
            )

        // The server knows the root only, so the client has to send the issuing certificate.
        val seen = connect(serverContext(SERVER, clientAuthority = AUTHORITY), context)
        assertEquals("CN=chained-client", seen)
    }

    @Test
    fun `a server that requires a client certificate refuses a client without one`() {
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")
        val context = clientContext(trustStore(trust.toKeyStoreFile(files)))

        assertThrows<IOException> {
            connect(serverContext(SERVER, clientAuthority = AUTHORITY), context)
        }
    }

    @Test
    fun `a client identity of another authority is refused`() {
        val other = TestCertificateAuthority("Other CA")
        val client = other.client("stranger")
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                "Client certificate",
                client.keyPem(),
                "Client key",
            )
        val trust = TrustMaterial.fromPem(AUTHORITY.certificatePem, "CA certificate")
        val context =
            clientContext(
                trustStore(trust.toKeyStoreFile(files)),
                identity.toKeyStoreFile(files = files),
            )

        assertThrows<IOException> {
            connect(serverContext(SERVER, clientAuthority = AUTHORITY), context)
        }
    }

    /** A trust store read from the file with the plain JDK. */
    private fun trustStore(file: KeyStoreFile): KeyStore = MaterialTestSupport.open(file)

    private fun trustStore(certificates: List<X509Certificate>): KeyStore =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { index, certificate ->
                setCertificateEntry("ca-$index", certificate)
            }
        }

    private fun clientContext(trustStore: KeyStore, identity: KeyStoreFile? = null): SSLContext {
        val trustManagers =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(trustStore) }
                .trustManagers
        val keyManagers = identity?.let {
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                .apply { init(MaterialTestSupport.open(it), it.password.reveal().toCharArray()) }
                .keyManagers
        }
        return SSLContext.getInstance("TLS").apply { init(keyManagers, trustManagers, null) }
    }

    /** The context of a server, built without the code under test. */
    private fun serverContext(
        server: TestIdentity,
        clientAuthority: TestCertificateAuthority? = null,
    ): ServerContext {
        val password = "server".toCharArray()
        val factory = CertificateFactory.getInstance("X.509")
        val chain =
            factory.generateCertificates(ByteArrayInputStream(server.chainPem.toByteArray()))
        val keyStore =
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry(
                    "server",
                    PemTestSupport.privateKey(server.keyPem()),
                    password,
                    chain.toTypedArray(),
                )
            }
        val keyManagers =
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                .apply { init(keyStore, password) }
                .keyManagers
        val trustManagers = clientAuthority?.let {
            val authorities =
                factory.generateCertificates(
                    ByteArrayInputStream(it.certificatePem.toByteArray()),
                )
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(trustStore(authorities.map { c -> c as X509Certificate })) }
                .trustManagers
        }
        val context = SSLContext.getInstance("TLS").apply { init(keyManagers, trustManagers, null) }
        return ServerContext(context, requireClient = clientAuthority != null)
    }

    private class ServerContext(val context: SSLContext, val requireClient: Boolean)

    /**
     * Opens one connection to a server on the loopback interface and exchanges one line each way.
     * Returns the subject of the client certificate that the server saw, or
     * [NO_CLIENT_CERTIFICATE].
     *
     * @throws IOException when the connection does not come about on either side.
     */
    private fun connect(server: ServerContext, client: SSLContext): String {
        val loopback = InetAddress.getLoopbackAddress()
        val executor = Executors.newSingleThreadExecutor()
        val listener =
            server.context.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
        try {
            listener.needClientAuth = server.requireClient
            listener.soTimeout = TIMEOUT_MILLIS
            val accepted =
                executor.submit(
                    Callable {
                        (listener.accept() as SSLSocket).use { socket ->
                            socket.soTimeout = TIMEOUT_MILLIS
                            socket.startHandshake()
                            val peer =
                                try {
                                    socket.session.peerPrincipal.name
                                } catch (_: SSLPeerUnverifiedException) {
                                    NO_CLIENT_CERTIFICATE
                                }
                            val reader = socket.inputStream.bufferedReader()
                            val line = reader.readLine()
                            socket.outputStream.write("$line $peer\n".toByteArray())
                            socket.outputStream.flush()
                            peer
                        }
                    },
                )
            val answer =
                (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket)
                    .use { socket ->
                        socket.soTimeout = TIMEOUT_MILLIS
                        // Verify the host name too, as a driver in a verifying mode does.
                        socket.sslParameters =
                            socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                        socket.startHandshake()
                        socket.outputStream.write("hello\n".toByteArray())
                        socket.outputStream.flush()
                        socket.inputStream.bufferedReader().readLine()
                            ?: throw IOException("the server closed the connection")
                    }
            val peer =
                try {
                    accepted.get(TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)
                } catch (e: ExecutionException) {
                    throw IOException("the server side failed", e.cause)
                }
            assertEquals("hello $peer", answer)
            return peer
        } finally {
            listener.close()
            executor.shutdownNow()
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 30_000
        private const val NO_CLIENT_CERTIFICATE = "no client certificate"
        private val DNS_NAMES = listOf("localhost")
        private val IP_ADDRESSES = listOf("127.0.0.1", "::1")

        private val AUTHORITY = TestCertificateAuthority("Root CA")
        private val SERVER = AUTHORITY.server(DNS_NAMES, IP_ADDRESSES)
    }
}
