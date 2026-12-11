/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.config

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.destination.postgres.config.PostgresSslConnectionParams.TRUST_STORE_PASSWORD_PROPERTY
import io.airbyte.integrations.destination.postgres.config.PostgresSslConnectionParams.TRUST_STORE_PROPERTY
import io.airbyte.integrations.destination.postgres.config.PostgresSslConnectionParams.TRUST_STORE_TYPE_PROPERTY
import io.airbyte.integrations.destination.postgres.spec.SslModeAllow
import io.airbyte.integrations.destination.postgres.spec.SslModeDisable
import io.airbyte.integrations.destination.postgres.spec.SslModePrefer
import io.airbyte.integrations.destination.postgres.spec.SslModeRequire
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyCa
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyFull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.KeyStore
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class PostgresSslConnectionParamsTest {

    private val trustStoreProperties =
        listOf(TRUST_STORE_PROPERTY, TRUST_STORE_PASSWORD_PROPERTY, TRUST_STORE_TYPE_PROPERTY)
    private lateinit var savedProperties: Map<String, String?>
    private lateinit var workingDirectoryBefore: Set<String>

    @BeforeEach
    fun saveState() {
        savedProperties = trustStoreProperties.associateWith { System.getProperty(it) }
        trustStoreProperties.forEach { System.clearProperty(it) }
        workingDirectoryBefore = workingDirectoryEntries()
    }

    @AfterEach
    fun restoreState() {
        savedProperties.forEach { (name, value) ->
            if (value == null) System.clearProperty(name) else System.setProperty(name, value)
        }
    }

    @ParameterizedTest
    @MethodSource("passwords")
    fun `verify-ca stores the CA certificate under the whole password`(password: String) {
        val params =
            PostgresSslConnectionParams.build(
                SslModeVerifyCa(caCertificate = CA_PEM, clientKeyPassword = password),
            )

        assertEquals(verifiedParams("verify-ca"), params)
        assertEquals(password, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY))
        assertEquals(setOf(CA), installedTrustStoreCertificates())
        assertEquals(workingDirectoryBefore, workingDirectoryEntries())
    }

    @ParameterizedTest
    @MethodSource("passwords")
    fun `verify-full stores the CA and client certificates under the whole password`(
        password: String,
    ) {
        val params =
            PostgresSslConnectionParams.build(
                SslModeVerifyFull(
                    caCertificate = CA_PEM,
                    clientCertificate = CLIENT_PEM,
                    clientKey = CLIENT_KEY_PLACEHOLDER,
                    clientKeyPassword = password,
                ),
            )

        assertEquals(verifiedParams("verify-full"), params)
        assertEquals(password, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY))
        assertEquals(setOf(CA, CLIENT), installedTrustStoreCertificates())
        assertEquals(workingDirectoryBefore, workingDirectoryEntries())
    }

    @Test
    fun `trust managers built from the stored trust store accept only the configured CA`() {
        PostgresSslConnectionParams.build(
            SslModeVerifyCa(caCertificate = CA_PEM, clientKeyPassword = "two words"),
        )

        val trustManagerFactory =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagerFactory.init(installedTrustStore())
        val acceptedIssuers =
            trustManagerFactory.trustManagers.filterIsInstance<X509TrustManager>().flatMap {
                it.acceptedIssuers.toList()
            }
        assertEquals(listOf<Certificate>(CA), acceptedIssuers)
    }

    @Test
    fun `the trust store is the only file in a directory private to the owner`() {
        PostgresSslConnectionParams.build(
            SslModeVerifyFull(
                caCertificate = CA_PEM,
                clientCertificate = CLIENT_PEM,
                clientKey = CLIENT_KEY_PLACEHOLDER,
            ),
        )

        val trustStorePath = Path.of(System.getProperty(TRUST_STORE_PROPERTY))
        val directory = trustStorePath.parent
        assertEquals(listOf(trustStorePath), directory.listDirectoryEntries())
        assertEquals(
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            ),
            Files.getPosixFilePermissions(directory),
        )
        assertNotEquals(Path.of("").toAbsolutePath(), directory)
    }

    @ParameterizedTest
    @MethodSource("absentPasswords")
    fun `an absent password is replaced by a generated one`(password: String?) {
        PostgresSslConnectionParams.build(
            SslModeVerifyCa(caCertificate = CA_PEM, clientKeyPassword = password),
        )

        assertFalse(System.getProperty(TRUST_STORE_PASSWORD_PROPERTY).isNullOrEmpty())
        assertEquals(setOf(CA), installedTrustStoreCertificates())
    }

    @Test
    fun `every certificate of a CA bundle is trusted`() {
        PostgresSslConnectionParams.build(SslModeVerifyCa(caCertificate = CA_PEM + OTHER_CA_PEM))

        assertEquals(setOf(CA, OTHER_CA), installedTrustStoreCertificates())
    }

    @Test
    fun `verify-full does not trust the issuers in a client certificate chain`() {
        PostgresSslConnectionParams.build(
            SslModeVerifyFull(
                caCertificate = CA_PEM,
                clientCertificate = CLIENT_PEM + OTHER_CA_PEM,
                clientKey = CLIENT_KEY_PLACEHOLDER,
            ),
        )

        assertEquals(setOf(CA, CLIENT), installedTrustStoreCertificates())
    }

    @Test
    fun `verify-full ignores a client certificate that is not a certificate`() {
        val params =
            PostgresSslConnectionParams.build(
                SslModeVerifyFull(
                    caCertificate = CA_PEM,
                    clientCertificate = "not-a-certificate",
                    clientKey = CLIENT_KEY_PLACEHOLDER,
                ),
            )

        assertEquals(verifiedParams("verify-full"), params)
        assertEquals(setOf(CA), installedTrustStoreCertificates())
    }

    @ParameterizedTest
    @MethodSource("invalidCaCertificates")
    fun `an invalid CA certificate is a config error that does not echo the value`(
        caCertificate: String,
    ) {
        val verifyCa =
            assertThrows<ConfigErrorException> {
                PostgresSslConnectionParams.build(SslModeVerifyCa(caCertificate = caCertificate))
            }
        val verifyFull =
            assertThrows<ConfigErrorException> {
                PostgresSslConnectionParams.build(
                    SslModeVerifyFull(
                        caCertificate = caCertificate,
                        clientCertificate = CLIENT_PEM,
                    ),
                )
            }

        for (error in listOf(verifyCa, verifyFull)) {
            assertEquals(PostgresSslConnectionParams.INVALID_CA_CERTIFICATE_MESSAGE, error.message)
            assertNull(error.cause)
        }
        assertNull(System.getProperty(TRUST_STORE_PROPERTY))
    }

    @Test
    fun `modes without certificates only set the SSL mode`() {
        for (sslMode in
            listOf(SslModeDisable(), SslModeAllow(), SslModePrefer(), SslModeRequire())) {
            assertEquals(
                mapOf("ssl" to "true", "sslmode" to sslMode.mode),
                PostgresSslConnectionParams.build(sslMode),
            )
        }
        assertNull(System.getProperty(TRUST_STORE_PROPERTY))
    }

    @Test
    fun `no SSL mode gives no parameters`() {
        assertTrue(PostgresSslConnectionParams.build(null).isEmpty())
        assertNull(System.getProperty(TRUST_STORE_PROPERTY))
    }

    private fun verifiedParams(mode: String) =
        mapOf(
            "ssl" to "true",
            "sslmode" to mode,
            "sslfactory" to "org.postgresql.ssl.DefaultJavaSSLFactory",
        )

    /** Loads the trust store the same way the JVM does: from the three system properties. */
    private fun installedTrustStore(): KeyStore {
        val trustStore = KeyStore.getInstance(System.getProperty(TRUST_STORE_TYPE_PROPERTY))
        Files.newInputStream(Path.of(System.getProperty(TRUST_STORE_PROPERTY))).use { input ->
            trustStore.load(input, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY).toCharArray())
        }
        return trustStore
    }

    private fun installedTrustStoreCertificates(): Set<Certificate> {
        val trustStore = installedTrustStore()
        return trustStore.aliases().toList().map { trustStore.getCertificate(it) }.toSet()
    }

    private fun workingDirectoryEntries(): Set<String> =
        Path.of("").toAbsolutePath().listDirectoryEntries().map { it.name }.toSet()

    companion object {
        // The connector does not read the client key, so the tests need no real key.
        private const val CLIENT_KEY_PLACEHOLDER = "client-key-placeholder"

        private val CA_PEM = resource("ssl/ca.crt")
        private val OTHER_CA_PEM = resource("ssl/other-ca.crt")
        private val CLIENT_PEM = resource("ssl/client.crt")
        private val CA = certificate(CA_PEM)
        private val OTHER_CA = certificate(OTHER_CA_PEM)
        private val CLIENT = certificate(CLIENT_PEM)

        private fun resource(name: String): String =
            PostgresSslConnectionParamsTest::class
                .java
                .classLoader
                .getResourceAsStream(name)!!
                .use { it.readBytes().toString(Charsets.UTF_8) }

        private fun certificate(pem: String): Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream())

        @JvmStatic
        fun passwords(): List<String> =
            listOf(
                "plain",
                "two words",
                "three  words here",
                " leading and trailing space ",
                "-leading-dash",
                "abc -keystore other -storetype JKS",
                "\"double\" and 'single' quotes",
                "back\\slash \$VAR `tick` ;|&",
                "tab\tand\nnew line",
                "pässwörd ключ",
            )

        @JvmStatic fun absentPasswords(): List<String?> = listOf(null, "")

        @JvmStatic
        fun invalidCaCertificates(): List<String> =
            listOf(
                "",
                "not-a-certificate",
                "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----\n",
            )
    }
}
