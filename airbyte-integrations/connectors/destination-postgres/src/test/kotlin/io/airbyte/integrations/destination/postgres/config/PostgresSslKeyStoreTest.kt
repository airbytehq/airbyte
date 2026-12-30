/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.config

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.destination.postgres.spec.SslModeAllow
import io.airbyte.integrations.destination.postgres.spec.SslModeDisable
import io.airbyte.integrations.destination.postgres.spec.SslModePrefer
import io.airbyte.integrations.destination.postgres.spec.SslModeRequire
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyCa
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyFull
import java.io.IOException
import java.io.StringWriter
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.UUID
import java.util.stream.Stream
import javax.security.auth.x500.X500Principal
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

internal class PostgresSslKeyStoreTest {

    private val factory = PostgresBeanFactory()

    @Test
    fun `plain modes keep the ssl flag and the mode`() {
        listOf(SslModeDisable(), SslModeAllow(), SslModePrefer(), SslModeRequire()).forEach {
            assertEquals(
                mapOf("ssl" to "true", "sslmode" to it.mode),
                factory.buildSslConnectionParams(it),
            )
        }
        assertEquals(emptyMap<String, String>(), factory.buildSslConnectionParams(null))
    }

    @Test
    fun `verify-ca writes the CA certificate and generates a password when none is set`() {
        val params = factory.buildSslConnectionParams(SslModeVerifyCa(caCertificate = CA_PEM))

        assertEquals(setOf("sslmode", "sslfactory", "sslrootcert", "sslpassword"), params.keys)
        assertEquals("verify-ca", params["sslmode"])
        assertEquals("org.postgresql.ssl.LibPQFactory", params["sslfactory"])
        assertEquals(CA_PEM, Files.readString(Paths.get(params.getValue("sslrootcert"))))
        assertDoesNotThrow { UUID.fromString(params["sslpassword"]) }
    }

    @Test
    fun `verify-ca uses the configured password`() {
        val params =
            factory.buildSslConnectionParams(
                SslModeVerifyCa(caCertificate = CA_PEM, clientKeyPassword = SPECIAL_PASSWORD),
            )

        assertEquals(setOf("sslmode", "sslfactory", "sslrootcert", "sslpassword"), params.keys)
        assertEquals(SPECIAL_PASSWORD, params["sslpassword"])
    }

    @Test
    fun `a blank CA certificate only sets the mode and the factory`() {
        val params =
            factory.buildSslConnectionParams(
                SslModeVerifyFull(
                    caCertificate = " ",
                    clientCertificate = RSA.certificatePem,
                    clientKey = RSA.pkcs8Pem,
                    clientKeyPassword = SPECIAL_PASSWORD,
                ),
            )

        assertEquals(
            mapOf("sslmode" to "verify-full", "sslfactory" to "org.postgresql.ssl.LibPQFactory"),
            params,
        )
    }

    @Test
    fun `verify-full without a client certificate or key has no key store`() {
        listOf(
                SslModeVerifyFull(caCertificate = CA_PEM, clientKey = RSA.pkcs8Pem),
                SslModeVerifyFull(caCertificate = CA_PEM, clientCertificate = RSA.certificatePem),
            )
            .forEach {
                val params = factory.buildSslConnectionParams(it)
                assertEquals(
                    setOf("sslmode", "sslfactory", "sslrootcert", "sslpassword"),
                    params.keys,
                )
                assertEquals("verify-full", params["sslmode"])
            }
    }

    @Test
    fun `verify-full builds a key store protected by a generated password`() {
        val params =
            factory.buildSslConnectionParams(
                SslModeVerifyFull(
                    caCertificate = CA_PEM,
                    clientCertificate = RSA.certificatePem,
                    clientKey = RSA.pkcs8Pem,
                    clientKeyPassword = "",
                ),
            )

        assertEquals(
            setOf("sslmode", "sslfactory", "sslrootcert", "sslpassword", "sslkey"),
            params.keys,
        )
        assertEquals(CA_PEM, Files.readString(Paths.get(params.getValue("sslrootcert"))))
        val password = params.getValue("sslpassword")
        assertDoesNotThrow { UUID.fromString(password) }
        assertKeyStoreHolds(params, password, RSA)
    }

    /** Passwords with spaces and punctuation are valid key store passwords. */
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                SPECIAL_PASSWORD,
                "two words",
                " leading and trailing ",
                "    ",
                "p@ss-word=1&2",
                "a",
            ],
    )
    fun `the client key password protects the key store`(password: String) {
        val params =
            factory.buildSslConnectionParams(
                SslModeVerifyFull(
                    caCertificate = CA_PEM,
                    clientCertificate = RSA.certificatePem,
                    clientKey = RSA.pkcs8Pem,
                    clientKeyPassword = password,
                ),
            )

        assertEquals(password, params["sslpassword"])
        assertKeyStoreHolds(params, password, RSA)
        // A part of the password does not open the key store.
        val firstWord = password.trim().split(Regex("\\s+")).first()
        if (firstWord != password) {
            assertThrows<IOException> { loadKeyStore(params, firstWord) }
        }
        assertThrows<IOException> { loadKeyStore(params, password + "x") }
    }

    /** The JDK's PKCS12 key store cannot use these passwords; they are rejected, not altered. */
    @ParameterizedTest
    @ValueSource(strings = ["tab\tseparated", "line\nbreak", "pässwörd", "null\u0000byte"])
    fun `a client key password the key store cannot use is a config error`(password: String) {
        val e =
            assertThrows<ConfigErrorException> {
                factory.buildSslConnectionParams(
                    SslModeVerifyFull(
                        caCertificate = CA_PEM,
                        clientCertificate = RSA.certificatePem,
                        clientKey = RSA.pkcs8Pem,
                        clientKeyPassword = password,
                    ),
                )
            }
        assertTrue(e.message!!.contains("printable ASCII"), e.message)
        assertFalse(e.message!!.contains(password), e.message)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("clientKeyFormats")
    fun `client key formats`(name: String, identity: Identity, keyPem: String, password: String) {
        val params =
            PostgresSslKeyStore.verifyingSslParams(
                mode = "verify-full",
                caCertificate = CA_PEM,
                clientCertificate = identity.certificatePem,
                clientKey = keyPem,
                clientKeyPassword = password,
            )

        assertTrue(params.getValue("sslkey").endsWith(".p12"), name)
        assertKeyStoreHolds(params, password, identity)
    }

    @Test
    fun `the key store keeps the whole client certificate chain`() {
        val params =
            PostgresSslKeyStore.verifyingSslParams(
                mode = "verify-ca",
                caCertificate = CA_PEM,
                clientCertificate = "\n  " + RSA.certificatePem + CA_PEM,
                clientKey = RSA.pkcs8Pem,
                clientKeyPassword = SPECIAL_PASSWORD,
            )

        val chain = loadKeyStore(params, SPECIAL_PASSWORD).getCertificateChain("user")
        assertEquals(listOf(RSA.certificate, CA.certificate), chain.toList())
    }

    @Test
    fun `an invalid client certificate or key is a config error`() {
        val invalid =
            listOf(
                RSA.certificatePem to "not a key",
                RSA.certificatePem to RSA.certificatePem,
                "not a certificate" to RSA.pkcs8Pem,
                // Encrypted keys need the right password.
                RSA.certificatePem to RSA.encryptedPkcs8Pem("right password"),
                RSA.certificatePem to RSA.encryptedPkcs1Pem("right password"),
            )
        invalid.forEach { (certificate, key) ->
            listOf("wrong password", null).forEach { password ->
                val e =
                    assertThrows<ConfigErrorException> {
                        PostgresSslKeyStore.verifyingSslParams(
                            mode = "verify-full",
                            caCertificate = CA_PEM,
                            clientCertificate = certificate,
                            clientKey = key,
                            clientKeyPassword = password,
                        )
                    }
                assertFalse(e.message!!.contains("password ="), e.message)
            }
        }
    }

    /**
     * The SSL files are built with the JDK and BouncyCastle APIs only: the connector classes do not
     * use the legacy CDK helper and do not rely on command line tools from the image.
     */
    @Test
    fun `connector classes do not rely on the legacy helper or on external tools`() {
        val classFiles = connectorClassFiles()
        val names = classFiles.map { it.first }
        assertTrue("PostgresSslKeyStore.class" in names, names.toString())
        assertTrue("PostgresBeanFactory.class" in names, names.toString())

        val forbidden = listOf("java/lang/Process", "PostgresSslConnectionUtils")
        val offenders =
            classFiles
                .filter { (_, bytes) ->
                    val content = String(bytes, StandardCharsets.ISO_8859_1)
                    forbidden.any { content.contains(it) }
                }
                .map { it.first }
        assertEquals(emptyList<String>(), offenders)
    }

    /** The compiled main classes of the connector, read from its class directory or its jar. */
    private fun connectorClassFiles(): List<Pair<String, ByteArray>> {
        val anchor = PostgresSslKeyStore::class.java
        val location = Paths.get(anchor.protectionDomain.codeSource.location.toURI())
        fun read(root: Path): List<Pair<String, ByteArray>> =
            Files.walk(root).use { paths ->
                paths
                    .filter { it.isRegularFile() && it.extension == "class" }
                    .map { it.fileName.toString() to Files.readAllBytes(it) }
                    .toList()
            }
        return if (Files.isDirectory(location)) {
            read(location)
        } else {
            FileSystems.newFileSystem(location).use { jar -> read(jar.getPath("/")) }
        }
    }

    private fun loadKeyStore(params: Map<String, String>, password: String): KeyStore =
        Files.newInputStream(Paths.get(params.getValue("sslkey"))).use {
            KeyStore.getInstance("PKCS12").apply { load(it, password.toCharArray()) }
        }

    private fun assertKeyStoreHolds(
        params: Map<String, String>,
        password: String,
        identity: Identity,
    ) {
        val keyStore = loadKeyStore(params, password)
        assertEquals(listOf("user"), keyStore.aliases().toList())
        assertEquals(identity.certificate, keyStore.getCertificate("user"))
        // The stored key is the one that belongs to the certificate.
        val key = keyStore.getKey("user", password.toCharArray()) as PrivateKey
        val algorithm = if (key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
        val message = "message".toByteArray(StandardCharsets.UTF_8)
        val signature =
            Signature.getInstance(algorithm).run {
                initSign(key)
                update(message)
                sign()
            }
        val verified =
            Signature.getInstance(algorithm).run {
                initVerify(identity.certificate.publicKey)
                update(message)
                verify(signature)
            }
        assertTrue(verified, "the key store key does not match the certificate")
    }

    /** A key pair and its certificate, generated for the test run. */
    class Identity(val keyPair: KeyPair, val certificate: X509Certificate) {
        val certificatePem: String = pem(certificate)
        /** `BEGIN RSA PRIVATE KEY` or `BEGIN EC PRIVATE KEY`. */
        val traditionalPem: String = pem(keyPair.private)
        /** `BEGIN PRIVATE KEY`. */
        val pkcs8Pem: String = pem(JcaPKCS8Generator(keyPair.private, null))

        fun encryptedPkcs1Pem(password: String): String {
            val encryptor =
                JcePEMEncryptorBuilder("AES-256-CBC").setProvider(BC).build(password.toCharArray())
            return StringWriter().use { out ->
                JcaPEMWriter(out).use { it.writeObject(keyPair.private, encryptor) }
                out.toString()
            }
        }

        fun encryptedPkcs8Pem(password: String): String {
            val encryptor =
                JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC)
                    .setProvider(BC)
                    .setPassword(password.toCharArray())
                    .build()
            return pem(JcaPKCS8Generator(keyPair.private, encryptor))
        }
    }

    companion object {
        private const val SPECIAL_PASSWORD = "pass word;'\"`\\ &|<>(){}*?!#%\$"
        private val BC = BouncyCastleProvider()

        private val CA: Identity = identity("RSA", "CN=test-ca")
        private val RSA: Identity = identity("RSA", "CN=test-client", issuer = CA)
        private val EC: Identity = identity("EC", "CN=test-client", issuer = CA)
        private val CA_PEM: String = CA.certificatePem

        @JvmStatic
        fun clientKeyFormats(): Stream<Arguments> =
            Stream.of(
                Arguments.of("RSA PKCS#1", RSA, RSA.traditionalPem, "storepass"),
                Arguments.of("RSA PKCS#8", RSA, RSA.pkcs8Pem, "storepass"),
                Arguments.of("EC SEC1", EC, EC.traditionalPem, "storepass"),
                Arguments.of("EC PKCS#8", EC, EC.pkcs8Pem, "storepass"),
                Arguments.of(
                    "RSA PKCS#1 encrypted",
                    RSA,
                    RSA.encryptedPkcs1Pem("key pass word"),
                    "key pass word",
                ),
                Arguments.of(
                    "RSA PKCS#8 encrypted",
                    RSA,
                    RSA.encryptedPkcs8Pem("key pass word"),
                    "key pass word",
                ),
                Arguments.of(
                    "RSA PKCS#1 encrypted, password of spaces",
                    RSA,
                    RSA.encryptedPkcs1Pem("    "),
                    "    ",
                ),
                Arguments.of(
                    "RSA PKCS#8 encrypted, password of spaces",
                    RSA,
                    RSA.encryptedPkcs8Pem("    "),
                    "    ",
                ),
                Arguments.of(
                    "EC PKCS#8 encrypted",
                    EC,
                    EC.encryptedPkcs8Pem("key pass word"),
                    "key pass word",
                ),
            )

        private fun identity(algorithm: String, subject: String, issuer: Identity? = null) =
            // BouncyCastle key pairs: their EC keys keep the curve inside the `EC PRIVATE KEY`
            // structure, as OpenSSL files do.
            KeyPairGenerator.getInstance(algorithm, BC)
                .apply {
                    if (algorithm == "EC") initialize(ECGenParameterSpec("secp256r1"))
                    else initialize(2048)
                }
                .generateKeyPair()
                .let { keyPair ->
                    val signingKey = issuer?.keyPair?.private ?: keyPair.private
                    val signatureAlgorithm =
                        if (signingKey.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
                    val now = System.currentTimeMillis()
                    val holder =
                        JcaX509v3CertificateBuilder(
                                issuer?.certificate?.subjectX500Principal ?: X500Principal(subject),
                                BigInteger.valueOf(now),
                                Date(now - 60_000),
                                Date(now + 3_600_000),
                                X500Principal(subject),
                                keyPair.public,
                            )
                            .build(JcaContentSignerBuilder(signatureAlgorithm).build(signingKey))
                    Identity(keyPair, JcaX509CertificateConverter().getCertificate(holder))
                }

        private fun pem(value: Any): String =
            StringWriter().use { out ->
                JcaPEMWriter(out).use { it.writeObject(value) }
                out.toString()
            }
    }
}
