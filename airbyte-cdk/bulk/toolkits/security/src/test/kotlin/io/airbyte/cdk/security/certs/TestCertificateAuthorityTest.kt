/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.HexFormat
import java.util.stream.Stream
import javax.net.ssl.SSLException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource

/** Checks what the test certificate authority produces with the JDK alone. */
class TestCertificateAuthorityTest {
    private val authority = TestCertificateAuthority()

    @Test
    fun authorityCertificateIsASelfSignedAuthority() {
        val certificate = authority.certificate
        assertEquals("CN=Test CA", certificate.subjectX500Principal.name)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        certificate.verify(certificate.publicKey)
        certificate.checkValidity()
        assertTrue(certificate.basicConstraints >= 0, "is an authority")
        assertTrue(certificate.keyUsage[KEY_CERT_SIGN], "may sign certificates")
        assertEquals(listOf(certificate), LoopbackTls.certificates(authority.certificatePem))
    }

    @Test
    fun twoAuthoritiesWithOneNameHaveDifferentKeys() {
        val other = TestCertificateAuthority()
        assertEquals(
            authority.certificate.subjectX500Principal,
            other.certificate.subjectX500Principal,
        )
        assertNotEquals(authority.certificate.publicKey, other.certificate.publicKey)
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun certificatePathValidatesForEveryAuthorityAlgorithm(algorithm: KeyAlgorithm) {
        val root = TestCertificateAuthority("Root of $algorithm", algorithm)
        val server = root.server(listOf("db.test"), algorithm = algorithm)
        assertEquals(server.certificatePem, server.chainPem)
        validate(root, server.chainPem)
        assertEquals(algorithm, server.algorithm)
    }

    @Test
    fun serverCertificateCarriesItsNamesAndPurpose() {
        val server = authority.server(listOf("db.test", "localhost"), listOf("127.0.0.1", "::1"))
        val certificate = server.certificate
        assertEquals("CN=db.test", certificate.subjectX500Principal.name)
        assertEquals(authority.certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertEquals(
            setOf(
                listOf(DNS_NAME, "db.test"),
                listOf(DNS_NAME, "localhost"),
                listOf(IP_ADDRESS, "127.0.0.1"),
                listOf(IP_ADDRESS, "0:0:0:0:0:0:0:1"),
            ),
            certificate.subjectAlternativeNames.map { it.toList() }.toSet(),
        )
        assertEquals(-1, certificate.basicConstraints, "is not an authority")
        assertEquals(listOf(SERVER_AUTH), certificate.extendedKeyUsage)
        assertTrue(certificate.keyUsage[DIGITAL_SIGNATURE])
        assertFalse(certificate.keyUsage[KEY_CERT_SIGN])
        certificate.checkValidity()
        validate(authority, server.chainPem)
    }

    @Test
    fun serverCertificateWithOnlyAnIpAddressIsNamedAfterIt() {
        val server = authority.server(emptyList(), listOf("127.0.0.1"))
        assertEquals("CN=127.0.0.1", server.certificate.subjectX500Principal.name)
        assertThrows(IllegalArgumentException::class.java) { authority.server(emptyList()) }
    }

    @Test
    fun serverCertificateHasTheChosenValidity() {
        val notBefore = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val notAfter = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
        val expired =
            authority.server(listOf("db.test"), notBefore = notBefore, notAfter = notAfter)
        assertEquals(notBefore, expired.certificate.notBefore.toInstant())
        assertEquals(notAfter, expired.certificate.notAfter.toInstant())
        assertThrows(CertificateExpiredException::class.java) {
            expired.certificate.checkValidity()
        }
        val failure =
            assertThrows(CertPathValidatorException::class.java) {
                validate(authority, expired.chainPem)
            }
        assertEquals(CertPathValidatorException.BasicReason.EXPIRED, failure.reason)
    }

    @Test
    fun clientCertificateCarriesItsNameAndPurpose() {
        val client = authority.client("db_user")
        assertEquals("CN=db_user", client.certificate.subjectX500Principal.name)
        assertEquals(listOf(CLIENT_AUTH), client.certificate.extendedKeyUsage)
        assertEquals(null, client.certificate.subjectAlternativeNames)
        assertEquals(-1, client.certificate.basicConstraints)
        validate(authority, client.chainPem)
    }

    @Test
    fun intermediateChainIsLeafFirstWithoutTheRoot() {
        val first = authority.intermediate("First intermediate")
        val second = first.intermediate("Second intermediate", KeyAlgorithm.RSA_2048)
        val server = second.server(listOf("db.test"))

        assertEquals(
            authority.certificate.subjectX500Principal,
            first.certificate.issuerX500Principal,
        )
        assertTrue(first.certificate.basicConstraints >= 0, "is an authority")
        assertEquals(
            listOf(server.certificate, second.certificate, first.certificate),
            LoopbackTls.certificates(server.chainPem),
        )
        assertEquals(listOf(server.certificate), LoopbackTls.certificates(server.certificatePem))
        validate(authority, server.chainPem)
        // Also from the intermediates as trust anchors, with the shorter paths.
        validate(first, server.certificatePem + second.certificatePem)
        validate(second, server.certificatePem)
        // Each authority knows the self-signed certificate above it.
        assertEquals(authority.certificatePem, authority.rootCertificatePem)
        assertEquals(authority.certificatePem, first.rootCertificatePem)
        assertEquals(authority.certificatePem, second.rootCertificatePem)
    }

    @Test
    fun pathDoesNotValidateWithoutItsIntermediateOrUnderAnotherAuthority() {
        val server = authority.intermediate("Intermediate").server(listOf("db.test"))
        assertThrows(CertPathValidatorException::class.java) {
            validate(authority, server.certificatePem)
        }
        assertThrows(CertPathValidatorException::class.java) {
            validate(TestCertificateAuthority(), server.chainPem)
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("supportedKeyForms")
    fun jdkReadsEveryKeyForm(algorithm: KeyAlgorithm, format: KeyFormat) {
        val identity = authority.client("db_user", algorithm)
        val passphrase = if (format.encrypted) PASSPHRASE else null
        val pem = identity.keyPem(format, passphrase)

        assertEquals(EXPECTED_LABEL.getValue(format to algorithm), JdkKeyReader.block(pem).label)
        assertTrue(pem.endsWith("-----\n"))
        assertTrue(pem.lines().all { it.length <= PEM_LINE_LENGTH }, "lines of 64 characters")
        assertBelongsTo(identity.certificate, JdkKeyReader.read(pem, passphrase))
    }

    @ParameterizedTest
    @EnumSource(KeyFormat::class, names = ["PKCS8_ENCRYPTED", "LEGACY_ENCRYPTED"])
    fun encryptedFormsOpenOnlyWithTheirPassphrase(format: KeyFormat) {
        val identity = authority.client("db_user", KeyAlgorithm.RSA_2048)
        val first = identity.keyPem(format, PASSPHRASE)
        val second = identity.keyPem(format, PASSPHRASE)
        assertNotEquals(first, second, "a new salt for each call")
        val plain = JdkKeyReader.block(identity.keyPem(KeyFormat.PKCS8)).content
        assertFalse(first.contains(Base64.getEncoder().encodeToString(plain).take(40)))
        assertArrayEquals(plain, JdkKeyReader.read(first, PASSPHRASE).encoded)
        assertArrayEquals(plain, JdkKeyReader.read(second, PASSPHRASE).encoded)
        assertThrows(Exception::class.java) { JdkKeyReader.read(first, "another passphrase") }
    }

    @Test
    fun legacyEncryptedFormCarriesTheHeadersOfItsCipher() {
        val block =
            JdkKeyReader.block(
                authority.client("db_user").keyPem(KeyFormat.LEGACY_ENCRYPTED, PASSPHRASE),
            )
        assertEquals(setOf("Proc-Type", "DEK-Info"), block.headers.keys)
        assertEquals("4,ENCRYPTED", block.headers["Proc-Type"])
        assertTrue(block.headers.getValue("DEK-Info").matches(Regex("AES-256-CBC,[0-9A-F]{32}")))
    }

    @Test
    fun sec1FormNamesItsCurveAndTheParametersBlockDecodesToTheSameName() {
        val block = JdkKeyReader.block(authority.client("db_user").keyPem(KeyFormat.SEC1))
        val curve = JdkKeyReader.block(TestCertificateAuthority.EC_P256_PARAMETERS_PEM)
        assertEquals("EC PARAMETERS", curve.label)
        assertEquals("06082a8648ce3d030107", HexFormat.of().formatHex(curve.content))
        assertTrue(
            HexFormat.of().formatHex(block.content).contains("a00a06082a8648ce3d030107"),
            "the key names prime256v1 in its parameters field",
        )
    }

    @Test
    fun keyFormRefusesWhatItCannotHold() {
        val rsa = authority.client("db_user", KeyAlgorithm.RSA_2048)
        val ec = authority.client("db_user", KeyAlgorithm.EC_P256)
        val ed = authority.client("db_user", KeyAlgorithm.ED25519)
        val refused =
            listOf<() -> String>(
                { rsa.keyPem(KeyFormat.SEC1) },
                { ec.keyPem(KeyFormat.PKCS1) },
                { ed.keyPem(KeyFormat.PKCS1) },
                { ed.keyPem(KeyFormat.SEC1) },
                { ed.keyPem(KeyFormat.LEGACY_ENCRYPTED, PASSPHRASE) },
                { rsa.keyPem(KeyFormat.PKCS8_ENCRYPTED) },
                { rsa.keyPem(KeyFormat.LEGACY_ENCRYPTED, "") },
                { rsa.keyPem(KeyFormat.PKCS8, PASSPHRASE) },
                { rsa.keyPem(KeyFormat.PKCS1, PASSPHRASE) },
            )
        refused.forEach { assertThrows(IllegalArgumentException::class.java) { it() } }
        assertEquals(15, KeyAlgorithm.entries.size * KeyFormat.entries.size)
        assertEquals(10, supportedKeyForms().count())
    }

    @Test
    fun descriptionsDoNotContainKeyMaterial() {
        val identity = authority.client("db_user")
        assertEquals("TestIdentity(CN=db_user, EC_P256)", identity.toString())
        assertEquals("TestCertificateAuthority(CN=Test CA)", authority.toString())
    }

    @ParameterizedTest(name = "{0} over {1}")
    @MethodSource("handshakes")
    fun jdkTlsHandshakeAcceptsServerAndClientIdentities(algorithm: KeyAlgorithm, protocol: String) {
        val root = TestCertificateAuthority("Root", algorithm)
        val issuer = root.intermediate("Issuing authority", algorithm)
        val server = issuer.server(listOf("localhost"), listOf("127.0.0.1"), algorithm = algorithm)
        val client = issuer.client("db_user", algorithm)
        val trust = LoopbackTls.trustStore(root)

        for (name in listOf("localhost", "127.0.0.1")) {
            val result = LoopbackTls.handshake(server, name, trust, client, trust, protocol)
            assertEquals(protocol, result.protocol)
            assertEquals(LoopbackTls.certificates(server.chainPem), result.serverChain)
            assertEquals(LoopbackTls.certificates(client.chainPem), result.clientChain)
        }
    }

    @Test
    fun jdkTlsHandshakeRefusesAnotherNameAnExpiredCertificateAndAnotherAuthority() {
        val trust = LoopbackTls.trustStore(authority)
        val valid = authority.server(listOf("localhost"))
        LoopbackTls.handshake(valid, "localhost", trust)

        val otherName = authority.server(listOf("other.invalid"))
        val expired =
            authority.server(
                listOf("localhost"),
                notBefore = Instant.now().minus(2, ChronoUnit.DAYS),
                notAfter = Instant.now().minus(1, ChronoUnit.HOURS),
            )
        val otherAuthority = TestCertificateAuthority("Other CA").server(listOf("localhost"))
        for (server in listOf(otherName, expired, otherAuthority)) {
            assertThrows(
                SSLException::class.java,
                { LoopbackTls.handshake(server, "localhost", trust) },
            ) {
                "$server"
            }
        }
    }

    @Test
    fun jdkTlsServerRefusesAClientOfAnotherAuthority() {
        val trust = LoopbackTls.trustStore(authority)
        val server = authority.server(listOf("localhost"))
        val stranger = TestCertificateAuthority("Other CA").client("db_user")
        LoopbackTls.assertRefused {
            LoopbackTls.handshake(server, "localhost", trust, stranger, trust)
        }
    }

    private fun validate(anchor: TestCertificateAuthority, pathPem: String) {
        val factory = CertificateFactory.getInstance("X.509")
        val path = factory.generateCertPath(LoopbackTls.certificates(pathPem))
        val parameters = PKIXParameters(setOf(TrustAnchor(anchor.certificate, null)))
        parameters.isRevocationEnabled = false
        CertPathValidator.getInstance("PKIX").validate(path, parameters)
    }

    /** A signature made with [key] verifies with the public key of [certificate]. */
    private fun assertBelongsTo(certificate: X509Certificate, key: PrivateKey) {
        val algorithm =
            when (certificate.publicKey.algorithm) {
                "RSA" -> "SHA256withRSA"
                "EC" -> "SHA256withECDSA"
                else -> "Ed25519"
            }
        val message = "signed by the key under test".toByteArray()
        val signature =
            Signature.getInstance(algorithm).run {
                initSign(key)
                update(message)
                sign()
            }
        val verified =
            Signature.getInstance(algorithm).run {
                initVerify(certificate.publicKey)
                update(message)
                verify(signature)
            }
        assertTrue(verified, "the key belongs to the certificate")
    }

    companion object {
        /** Letters outside ASCII and outside Latin-1, to pin the passphrase encoding (UTF-8). */
        private const val PASSPHRASE = "pässphrase-ключ-鍵"
        private const val PEM_LINE_LENGTH = 64
        private const val DNS_NAME = 2
        private const val IP_ADDRESS = 7
        private const val DIGITAL_SIGNATURE = 0
        private const val KEY_CERT_SIGN = 5
        private const val SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
        private const val CLIENT_AUTH = "1.3.6.1.5.5.7.3.2"

        private val EXPECTED_LABEL: Map<Pair<KeyFormat, KeyAlgorithm>, String> =
            KeyAlgorithm.entries.associate { (KeyFormat.PKCS8 to it) to "PRIVATE KEY" } +
                KeyAlgorithm.entries.associate {
                    (KeyFormat.PKCS8_ENCRYPTED to it) to "ENCRYPTED PRIVATE KEY"
                } +
                mapOf(
                    (KeyFormat.PKCS1 to KeyAlgorithm.RSA_2048) to "RSA PRIVATE KEY",
                    (KeyFormat.LEGACY_ENCRYPTED to KeyAlgorithm.RSA_2048) to "RSA PRIVATE KEY",
                    (KeyFormat.SEC1 to KeyAlgorithm.EC_P256) to "EC PRIVATE KEY",
                    (KeyFormat.LEGACY_ENCRYPTED to KeyAlgorithm.EC_P256) to "EC PRIVATE KEY",
                )

        @JvmStatic
        fun supportedKeyForms(): Stream<Arguments> =
            KeyAlgorithm.entries
                .flatMap { algorithm ->
                    KeyFormat.entries
                        .filter { it.supports(algorithm) }
                        .map { Arguments.of(algorithm, it) }
                }
                .stream()

        @JvmStatic
        fun handshakes(): Stream<Arguments> =
            KeyAlgorithm.entries
                .flatMap { listOf(Arguments.of(it, "TLSv1.3"), Arguments.of(it, "TLSv1.2")) }
                .stream()
    }
}
