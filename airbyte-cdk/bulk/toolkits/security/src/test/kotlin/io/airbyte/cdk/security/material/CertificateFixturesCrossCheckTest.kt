/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.certs.LoopbackTls
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.material.MaterialTestSupport.subjects
import io.airbyte.cdk.security.pem.PemCertificates
import io.airbyte.cdk.security.pem.PemPrivateKeys
import io.airbyte.cdk.security.pem.PemTestSupport
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import java.io.IOException
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.stream.Stream
import javax.net.ssl.SSLException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The two halves of the toolkit against each other: what the certificate fixtures write, read by
 * the PEM readers and the certificate material of the main code.
 *
 * The halves do not share an implementation of the formats. The fixtures encrypt a key with the
 * ciphers and digests of the JDK, from the UTF-8 bytes of the passphrase, as the formats define it;
 * the readers decode with BouncyCastle. A key or a chain that goes through both proves both. The
 * connections are made by the TLS implementation of the JDK over the loopback interface, without a
 * container.
 */
class CertificateFixturesCrossCheckTest {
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

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("keyForms")
    fun `every key the fixtures write is read and belongs to its certificate`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
        passphrase: String?,
    ) {
        val client = CLIENTS.getValue(algorithm)
        val keyPem = client.keyPem(format, passphrase)

        val given = passphrase?.toCharArray()
        val key = PemPrivateKeys.parse(keyPem, KEY_SETTING, given, PASSPHRASE_SETTING)
        assertTrue(PemTestSupport.isPair(key, client.certificate.publicKey))
        assertEquals(passphrase, given?.let { String(it) }, "the passphrase stays as it was")

        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                keyPem,
                KEY_SETTING,
                passphrase?.toCharArray(),
                PASSPHRASE_SETTING,
            )
        assertEquals(LoopbackTls.certificates(client.chainPem), identity.certificateChain)
        assertTrue(PemTestSupport.isPair(identity.privateKey, client.certificate.publicKey))

        // The key of another identity of the same algorithm, in the same form, is refused.
        val other = OTHER_CLIENTS.getValue(algorithm).keyPem(format, passphrase)
        assertConfigError(
            "$KEY_SETTING: the private key does not belong to the certificate in " +
                "$CERTIFICATE_SETTING.",
            inputs = listOf(other, client.chainPem),
            secrets = listOfNotNull(passphrase),
        ) {
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                other,
                KEY_SETTING,
                passphrase?.toCharArray(),
                PASSPHRASE_SETTING,
            )
        }
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("encryptedKeyForms")
    fun `an encrypted key of the fixtures opens with its passphrase only`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
        passphrase: String,
    ) {
        val keyPem = CLIENTS.getValue(algorithm).keyPem(format, passphrase)
        // The passphrases of the table do not open each other's keys either.
        val others = PASSPHRASES.filter { it != passphrase } + (passphrase + "x")
        for (other in others) {
            assertConfigError(
                "$PASSPHRASE_SETTING: the passphrase does not open the private key.",
                inputs = listOf(keyPem),
                secrets = listOf(passphrase, other),
            ) {
                PemPrivateKeys.parse(keyPem, KEY_SETTING, other.toCharArray(), PASSPHRASE_SETTING)
            }
        }
        assertConfigError(
            "$KEY_SETTING: the private key is encrypted. Enter its passphrase in " +
                "$PASSPHRASE_SETTING.",
            inputs = listOf(keyPem),
            secrets = listOf(passphrase),
        ) {
            PemPrivateKeys.parse(keyPem, KEY_SETTING, null, PASSPHRASE_SETTING)
        }
    }

    @Test
    fun `the parameters block of the fixtures goes in front of a SEC1 key`() {
        val client = CLIENTS.getValue(KeyAlgorithm.EC_P256)
        val content =
            TestCertificateAuthority.EC_P256_PARAMETERS_PEM + client.keyPem(KeyFormat.SEC1)
        val key = PemPrivateKeys.parse(content, KEY_SETTING)
        assertTrue(PemTestSupport.isPair(key, client.certificate.publicKey))
    }

    @Test
    fun `a bundle of the fixtures is trusted certificate by certificate`() {
        val authorities = listOf(ROOT, OTHER_ROOT, ISSUING)
        val bundle = authorities.joinToString("") { it.certificatePem }
        val expected: List<X509Certificate> = authorities.map { it.certificate }

        assertEquals(expected, PemCertificates.parse(bundle, CA_SETTING))
        val trust = TrustMaterial.fromPem(bundle, CA_SETTING)
        assertEquals(expected, trust.certificates)
        assertEquals(expected, MaterialTestSupport.readCertificates(trust.toPemFile(files)))
        val store: KeyStore = MaterialTestSupport.open(trust.toKeyStoreFile(files))
        assertEquals(expected, expected.indices.map { store.getCertificate("certificate-$it") })
    }

    @Test
    fun `an intermediate chain of the fixtures is read leaf first without the root`() {
        val policy = ROOT.intermediate("Policy CA", KeyAlgorithm.RSA_2048)
        val issuing = policy.intermediate("Deep issuing CA", KeyAlgorithm.ED25519)
        val client = issuing.client("deep-client")

        val chain = PemCertificates.parse(client.chainPem, CERTIFICATE_SETTING)
        assertEquals(
            listOf("CN=deep-client", "CN=Deep issuing CA", "CN=Policy CA"),
            subjects(chain),
        )
        assertEquals(listOf(client.certificate, issuing.certificate, policy.certificate), chain)
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                client.keyPem(),
                KEY_SETTING,
            )
        assertEquals(chain, identity.certificateChain)
        val store: KeyStore = MaterialTestSupport.open(identity.toKeyStoreFile("user", files))
        assertEquals(chain, store.getCertificateChain("user").toList())

        // The same certificates in another order are not a chain.
        val unordered = client.certificatePem + policy.certificatePem + issuing.certificatePem
        assertConfigError(
            "$CERTIFICATE_SETTING: the certificates are not a chain. Paste the client " +
                "certificate first, then the certificate of its issuer, and so on.",
            inputs = listOf(unordered, client.keyPem()),
        ) {
            ClientIdentity.fromPem(unordered, CERTIFICATE_SETTING, client.keyPem(), KEY_SETTING)
        }
    }

    @ParameterizedTest(name = "{0} over {1}")
    @MethodSource("handshakes")
    fun `the files of the toolkit connect a client to a server of the fixtures`(
        algorithm: KeyAlgorithm,
        protocol: String,
    ) {
        val root = TestCertificateAuthority("Handshake root", algorithm)
        val issuing = root.intermediate("Handshake issuing CA", algorithm)
        val server = issuing.server(DNS_NAMES, IP_ADDRESSES, algorithm = algorithm)
        val client = issuing.client("client-$algorithm", algorithm)
        // The form with the most steps for each algorithm, with a passphrase outside ASCII.
        val format =
            if (KeyFormat.LEGACY_ENCRYPTED.supports(algorithm)) KeyFormat.LEGACY_ENCRYPTED
            else KeyFormat.PKCS8_ENCRYPTED

        // The client is given the root alone, and its own chain up to the root.
        val trust = TrustMaterial.fromPem(root.certificatePem, CA_SETTING)
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                client.keyPem(format, NON_ASCII_PASSPHRASE),
                KEY_SETTING,
                NON_ASCII_PASSPHRASE.toCharArray(),
                PASSPHRASE_SETTING,
            )
        val identityFile = identity.toKeyStoreFile(alias = "user", files = files)

        for (name in listOf("localhost", "127.0.0.1")) {
            val result =
                LoopbackTls.handshake(
                    server = server,
                    serverName = name,
                    clientTrust = MaterialTestSupport.open(trust.toKeyStoreFile(files)),
                    serverTrust = LoopbackTls.trustStore(root),
                    protocol = protocol,
                    clientStore = identityStore(identityFile),
                )
            assertEquals(protocol, result.protocol)
            assertEquals(LoopbackTls.certificates(server.chainPem), result.serverChain)
            assertEquals(LoopbackTls.certificates(client.chainPem), result.clientChain)
        }
    }

    @Test
    fun `the PEM trust file of the toolkit verifies a server of the fixtures`() {
        val server = ISSUING.server(DNS_NAMES, IP_ADDRESSES)
        val trust =
            TrustMaterial.fromPem(OTHER_ROOT.certificatePem + ROOT.certificatePem, CA_SETTING)
        val certificates = MaterialTestSupport.readCertificates(trust.toPemFile(files))
        val store =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                certificates.forEachIndexed { index, certificate ->
                    setCertificateEntry("ca-$index", certificate)
                }
            }

        val result = LoopbackTls.handshake(server, "localhost", store)
        assertEquals(LoopbackTls.certificates(server.chainPem), result.serverChain)
    }

    @Test
    fun `a trust file of the toolkit refuses the servers the fixtures make wrong`() {
        val trust = TrustMaterial.fromPem(ROOT.certificatePem, CA_SETTING)
        val store: KeyStore = MaterialTestSupport.open(trust.toKeyStoreFile(files))
        LoopbackTls.handshake(ROOT.server(DNS_NAMES, IP_ADDRESSES), "localhost", store)

        val otherName = ROOT.server(listOf("other.invalid"))
        val expired =
            ROOT.server(
                DNS_NAMES,
                IP_ADDRESSES,
                notBefore = Instant.now().minus(2, ChronoUnit.DAYS),
                notAfter = Instant.now().minus(1, ChronoUnit.HOURS),
            )
        val otherAuthority = OTHER_ROOT.server(DNS_NAMES, IP_ADDRESSES)
        for (server in listOf(otherName, expired, otherAuthority)) {
            assertThrows<SSLException>("$server") {
                LoopbackTls.handshake(server, "localhost", store)
            }
        }
    }

    @Test
    fun `a server refuses the identity file of a client of another authority`() {
        val trust = TrustMaterial.fromPem(ROOT.certificatePem, CA_SETTING)
        val stranger = OTHER_ROOT.client("stranger")
        val identity =
            ClientIdentity.fromPem(
                stranger.chainPem,
                CERTIFICATE_SETTING,
                stranger.keyPem(KeyFormat.PKCS8_ENCRYPTED, NON_ASCII_PASSPHRASE),
                KEY_SETTING,
                NON_ASCII_PASSPHRASE.toCharArray(),
                PASSPHRASE_SETTING,
            )

        assertThrows<IOException> {
            LoopbackTls.handshake(
                server = ROOT.server(DNS_NAMES, IP_ADDRESSES),
                serverName = "localhost",
                clientTrust = MaterialTestSupport.open(trust.toKeyStoreFile(files)),
                serverTrust = LoopbackTls.trustStore(ROOT),
                clientStore = identityStore(identity.toKeyStoreFile(files = files)),
            )
        }
    }

    /** The identity file opened the way a driver does: type, path and password. */
    private fun identityStore(file: KeyStoreFile): LoopbackTls.IdentityStore =
        LoopbackTls.IdentityStore(
            MaterialTestSupport.open(file),
            file.password.reveal().toCharArray(),
        )

    companion object {
        private const val CA_SETTING = "CA certificate"
        private const val CERTIFICATE_SETTING = "Client certificate"
        private const val KEY_SETTING = "Client key"
        private const val PASSPHRASE_SETTING = "Client key password"
        private const val ASCII_PASSPHRASE = "key passphrase"

        /** Latin, Cyrillic and CJK letters and a character outside the basic plane. */
        private const val NON_ASCII_PASSPHRASE = "pässwörd-ключ-鍵-🔑"
        private val PASSPHRASES = listOf(ASCII_PASSPHRASE, NON_ASCII_PASSPHRASE)
        private val DNS_NAMES = listOf("localhost")
        private val IP_ADDRESSES = listOf("127.0.0.1", "::1")

        private val ROOT = TestCertificateAuthority("Root CA")
        private val OTHER_ROOT = TestCertificateAuthority("Other root CA", KeyAlgorithm.RSA_2048)
        private val ISSUING = ROOT.intermediate("Issuing CA")
        private val CLIENTS: Map<KeyAlgorithm, TestIdentity> =
            KeyAlgorithm.entries.associateWith { ISSUING.client("client-$it", it) }
        private val OTHER_CLIENTS: Map<KeyAlgorithm, TestIdentity> =
            KeyAlgorithm.entries.associateWith { ISSUING.client("other-$it", it) }

        /**
         * Every form in which the fixtures write a key of every algorithm; the encrypted forms once
         * with each passphrase.
         */
        @JvmStatic
        fun keyForms(): Stream<Arguments> =
            KeyAlgorithm.entries
                .flatMap { algorithm ->
                    KeyFormat.entries
                        .filter { it.supports(algorithm) }
                        .flatMap { format ->
                            if (format.encrypted) {
                                PASSPHRASES.map { Arguments.of(algorithm, format, it) }
                            } else {
                                listOf(Arguments.of(algorithm, format, null))
                            }
                        }
                }
                .stream()

        @JvmStatic
        fun encryptedKeyForms(): Stream<Arguments> = keyForms().filter { it.get()[2] != null }

        @JvmStatic
        fun handshakes(): Stream<Arguments> =
            KeyAlgorithm.entries
                .flatMap { listOf(Arguments.of(it, "TLSv1.3"), Arguments.of(it, "TLSv1.2")) }
                .stream()
    }
}
