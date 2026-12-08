/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import com.microsoft.sqlserver.jdbc.SQLServerDataSource
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.createTunnelSession
import io.airbyte.cdk.util.Jsons
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.verify
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class MssqlTrustStoreTest {
    private val firstCertificate = resource("certificates/test-ca-1.pem")
    private val secondCertificate = resource("certificates/test-ca-2.pem")

    @Test
    fun `writes one certificate to a trust store the password opens`() {
        val trustStore = MssqlTrustStore.fromCertificates(firstCertificate)
        assertEquals(listOf("CN=airbyte-test-ca-1"), subjects(trustStore))
    }

    @Test
    fun `writes every certificate of a bundle`() {
        val bundle = "\n  $firstCertificate\n$secondCertificate\n"
        val trustStore = MssqlTrustStore.fromCertificates(bundle)
        assertEquals(listOf("CN=airbyte-test-ca-1", "CN=airbyte-test-ca-2"), subjects(trustStore))
    }

    /**
     * source-mssql builds its trust store from the first certificate of the value and ignores what
     * follows it. A value that works there has to work here.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("valuesSourceMssqlAccepts")
    fun `accepts the values source-mssql accepts`(case: String, certificate: String) {
        assertEquals("CN=airbyte-test-ca-1", sourceMssqlCertificate(certificate), case)
        val trustStore = MssqlTrustStore.fromCertificates(certificate)
        assertEquals(listOf("CN=airbyte-test-ca-1"), subjects(trustStore), case)
    }

    @Test
    fun `keeps the certificates before content that is not a certificate`() {
        val value = "$firstCertificate\n$secondCertificate\n$NOT_A_CERTIFICATE\n$firstCertificate"
        val trustStore = MssqlTrustStore.fromCertificates(value)
        assertEquals(listOf("CN=airbyte-test-ca-1", "CN=airbyte-test-ca-2"), subjects(trustStore))
    }

    @Test
    fun `writes every certificate of a bundle with text between them`() {
        val bundle = "subject=CN = one\n$firstCertificate\nsubject=CN = two\n$secondCertificate"
        val trustStore = MssqlTrustStore.fromCertificates(bundle)
        assertEquals(listOf("CN=airbyte-test-ca-1", "CN=airbyte-test-ca-2"), subjects(trustStore))
    }

    @Test
    fun `generates a password for each trust store`() {
        val first = MssqlTrustStore.fromCertificates(firstCertificate)
        val second = MssqlTrustStore.fromCertificates(firstCertificate)
        assertNotEquals(first.password, second.password)
        assertNotEquals(first.path, second.path)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "not-a-certificate-must-stay-private",
                "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----",
                "-----BEGIN CERTIFICATE-----",
            ],
    )
    fun `rejects other content without the value`(certificate: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(certificate = certificate),
            )
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals(
            "Certificate must contain one or more PEM-encoded X.509 certificates.",
            error.message,
        )
        assertNull(error.cause)
    }

    // Static mocks are global: tests that mock the tunnel must not overlap.
    @ResourceLock("createTunnelSession")
    @Test
    fun `rejects a bad certificate before creating a tunnel`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(certificate = "not a certificate"),
                ssh = SshPasswordAuthTunnelMethod("ssh.example.com", 22, "user", "password"),
            )
        mockkStatic(::createTunnelSession) {
            every { createTunnelSession(any(), any(), any()) } throws
                AssertionError("Unexpected tunnel creation")
            assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
            verify(exactly = 0) { createTunnelSession(any(), any(), any()) }
        }
    }

    @Test
    fun `gives the driver the trust store through the data source`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod =
                    EncryptedVerify(
                        hostNameInCertificate = "db.example.com",
                        certificate = firstCertificate,
                    ),
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("PKCS12", dataSource.trustStoreType)
        assertEquals(
            listOf("CN=airbyte-test-ca-1"),
            subjects(
                MssqlTrustStore.TrustStore(dataSource.trustStore, trustStorePassword(dataSource)!!),
            ),
        )
        assertTrue(dataSource.url.contains(";encrypt=true"), dataSource.url)
        assertTrue(
            dataSource.url.contains(";hostNameInCertificate={db.example.com}"),
            dataSource.url,
        )
        assertFalse(dataSource.url.contains("trustStore", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `ignores saved trust store settings when a certificate is set`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod =
                    EncryptedVerify(
                        trustStoreName = "saved-name",
                        trustStorePassword = "saved-password",
                        certificate = firstCertificate,
                    ),
            )
        val dataSource = config.toSQLServerDataSource()
        assertNotEquals("saved-name", dataSource.trustStore)
        assertNotEquals("saved-password", trustStorePassword(dataSource))
        assertTrue(Files.exists(Path.of(dataSource.trustStore)))
        assertFalse(dataSource.url.contains("saved-", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `opens the generated trust store when JDBC parameters carry a trust store password`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(certificate = firstCertificate),
                jdbcUrlParams = "trustStorePassword=other-password",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals(
            listOf("CN=airbyte-test-ca-1"),
            subjects(
                MssqlTrustStore.TrustStore(dataSource.trustStore, trustStorePassword(dataSource)!!),
            ),
        )
        assertFalse(
            dataSource.url.contains("trustStorePassword", ignoreCase = true),
            dataSource.url,
        )
    }

    /** The data source settings win over the URL, so the driver opens the generated store. */
    @Test
    fun `the certificate wins over every other trust store setting`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod =
                    EncryptedVerify(
                        trustStoreName = "saved-name",
                        trustStorePassword = "saved-password",
                        certificate = firstCertificate,
                    ),
                jdbcUrlParams = "trustStoreType=JKS;trustStorePassword=x",
            )
        val dataSource = config.toSQLServerDataSource()
        assertTrue(Files.exists(Path.of(dataSource.trustStore)), dataSource.trustStore)
        assertEquals("PKCS12", dataSource.trustStoreType)
        val password = trustStorePassword(dataSource)!!
        assertNotEquals("x", password)
        assertNotEquals("saved-password", password)
        assertEquals(
            listOf("CN=airbyte-test-ca-1"),
            subjects(MssqlTrustStore.TrustStore(dataSource.trustStore, password)),
        )
        assertFalse(dataSource.url.contains("password", ignoreCase = true), dataSource.url)
        assertFalse(dataSource.url.contains("saved-", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `loads a saved configuration that carries the hidden trust store settings`() {
        val config =
            savedConfiguration(
                mapOf(
                    "name" to "encrypted_verify_certificate",
                    "trustStoreName" to "saved-name",
                    "trustStorePassword" to "saved-password",
                    "hostNameInCertificate" to "db.example.com",
                    "certificate" to firstCertificate,
                ),
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals(
            listOf("CN=airbyte-test-ca-1"),
            subjects(
                MssqlTrustStore.TrustStore(dataSource.trustStore, trustStorePassword(dataSource)!!),
            ),
        )
        assertNotEquals("saved-password", trustStorePassword(dataSource))
        assertTrue(dataSource.url.contains(";hostNameInCertificate={db.example.com}"))
        assertFalse(dataSource.url.contains("saved", ignoreCase = true), dataSource.url)
        assertFalse(dataSource.url.contains("trustStore", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `a saved configuration with only the hidden settings uses the default trust store`() {
        val config =
            savedConfiguration(
                mapOf(
                    "name" to "encrypted_verify_certificate",
                    "trustStoreName" to "saved-name",
                    "trustStorePassword" to "saved-password",
                ),
            )
        val dataSource = config.toSQLServerDataSource()
        assertTrue(dataSource.trustStore.isNullOrEmpty(), dataSource.trustStore)
        assertNull(trustStorePassword(dataSource))
        assertTrue(dataSource.url.contains(";encrypt=true"), dataSource.url)
        assertFalse(dataSource.url.contains("saved", ignoreCase = true), dataSource.url)
        assertFalse(dataSource.url.contains("trustStore", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `rejects a saved configuration with a JDBC trust store without its values`() {
        for (certificate in listOf(null, firstCertificate)) {
            val config =
                savedConfiguration(
                    mapOf(
                        "name" to "encrypted_verify_certificate",
                        "trustStoreName" to "saved-name",
                        "trustStorePassword" to "saved-password",
                        "certificate" to certificate,
                    ),
                    jdbcUrlParams = "trustStore=/saved/store.jks;trustStoreType=JKS",
                )
            val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
            assertEquals(
                "JDBC parameter 'trustStore' is not supported, because it names a file on the " +
                    "connector's file system. To verify the server with your own certificate, " +
                    "set SSL Method to Encrypted (verify certificate) and paste the certificate " +
                    "into Certificate.",
                error.message,
            )
            assertNull(error.cause)
        }
    }

    /** JDBC URL Params cannot name a trust store, so the saved password has no store to open. */
    @Test
    fun `never sends the saved trust store password`() {
        for (parameters in listOf(null, "loginTimeout=30", "trustStoreType=JKS")) {
            val config =
                savedConfiguration(
                    mapOf(
                        "name" to "encrypted_verify_certificate",
                        "trustStoreName" to "saved-name",
                        "trustStorePassword" to "saved-password",
                    ),
                    jdbcUrlParams = parameters,
                )
            val dataSource = config.toSQLServerDataSource()
            assertNull(trustStorePassword(dataSource))
            assertTrue(dataSource.trustStore.isNullOrEmpty(), dataSource.trustStore)
            assertFalse(dataSource.url.contains("saved-", ignoreCase = true), dataSource.url)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "  \n"])
    fun `uses the default trust store without a certificate`(certificate: String) {
        for (sslMethod in
            listOf(
                EncryptedVerify(certificate = certificate),
                EncryptedVerify(trustStoreName = "saved-name", trustStorePassword = "saved"),
                EncryptedVerify(),
            )) {
            val dataSource =
                DataSourceFactoryTest.Fixtures.defaultConfig
                    .copy(sslMethod = sslMethod)
                    .toSQLServerDataSource()
            assertTrue(dataSource.trustStore.isNullOrEmpty(), dataSource.trustStore)
            assertNull(trustStorePassword(dataSource))
            assertTrue(dataSource.url.contains(";encrypt=true"), dataSource.url)
            assertFalse(dataSource.url.contains("trustStore", ignoreCase = true), dataSource.url)
        }
    }

    @Test
    fun `reads saved configurations with the old and new settings`() {
        val saved =
            Jsons.readValue(
                """
                {
                  "name": "encrypted_verify_certificate",
                  "trustStoreName": "saved-name",
                  "trustStorePassword": "saved-password",
                  "hostNameInCertificate": "db.example.com",
                  "certificate": "saved-certificate"
                }
                """
                    .trimIndent(),
                EncryptionMethod::class.java,
            ) as EncryptedVerify
        assertEquals("saved-name", saved.trustStoreName)
        assertEquals("saved-password", saved.trustStorePassword)
        assertEquals("db.example.com", saved.hostNameInCertificate)
        assertEquals("saved-certificate", saved.certificate)

        val older =
            Jsons.readValue(
                """{"name": "encrypted_verify_certificate", "trustStoreName": "saved-name"}""",
                EncryptionMethod::class.java,
            ) as EncryptedVerify
        assertNull(older.certificate)
    }

    /** Builds the configuration the way the connector does from its saved JSON. */
    private fun savedConfiguration(
        sslMethod: Map<String, Any?>,
        jdbcUrlParams: String? = null,
    ): MSSQLConfiguration {
        val json =
            Jsons.writeValueAsString(
                mapOf(
                    "host" to "localhost",
                    "port" to 1433,
                    "database" to "master",
                    "schema" to "dbo",
                    "user" to "airbyte",
                    "password" to "not-a-real-password",
                    "jdbc_url_params" to jdbcUrlParams,
                    "ssl_method" to sslMethod,
                    "load_type" to mapOf("load_type" to "INSERT"),
                ),
            )
        val specification =
            ValidatedJsonUtils.parseUnvalidated(json, MSSQLSpecification::class.java)
        return MSSQLConfigurationFactory().makeWithoutExceptionHandling(specification)
    }

    /** The parsing of `SSLCertificateUtils.keyStoreFromCertificate`, which source-mssql uses. */
    private fun sourceMssqlCertificate(value: String): String {
        val input = BufferedInputStream(ByteArrayInputStream(value.toByteArray(Charsets.UTF_8)))
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(input)
        return (certificate as X509Certificate).subjectX500Principal.name
    }

    private fun subjects(trustStore: MssqlTrustStore.TrustStore): List<String> {
        val keyStore = KeyStore.getInstance(MssqlTrustStore.TYPE)
        Files.newInputStream(Path.of(trustStore.path)).use {
            keyStore.load(it, trustStore.password.toCharArray())
        }
        return keyStore.aliases().toList().sorted().map {
            (keyStore.getCertificate(it) as X509Certificate).subjectX500Principal.name
        }
    }

    private fun trustStorePassword(dataSource: SQLServerDataSource): String? {
        // The driver exposes this getter only within its package.
        val getter = SQLServerDataSource::class.java.getDeclaredMethod("getTrustStorePassword")
        getter.isAccessible = true
        return getter.invoke(dataSource) as String?
    }

    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader.getResource(name)) { name }.readText().trim()

    companion object {
        private const val NOT_A_CERTIFICATE =
            "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----"

        @JvmStatic
        fun valuesSourceMssqlAccepts(): List<Arguments> {
            val certificate =
                requireNotNull(
                        MssqlTrustStoreTest::class
                            .java
                            .classLoader
                            .getResource("certificates/test-ca-1.pem"),
                    )
                    .readText()
                    .trim()
            // Not a key: only the block markers matter here.
            val otherBlock = NOT_A_CERTIFICATE.replace("CERTIFICATE", "PRIVATE KEY")
            return listOf(
                Arguments.of("one certificate", certificate),
                Arguments.of("surrounding blank lines", "\n\n$certificate\n\n"),
                Arguments.of("Windows line endings", certificate.replace("\n", "\r\n") + "\r\n"),
                Arguments.of("text before", "Bag Attributes\nsubject=CN = a\n$certificate"),
                Arguments.of("text after", "$certificate\nexported for Airbyte\n"),
                Arguments.of("another block after", "$certificate\n$otherBlock"),
                Arguments.of("damaged certificate after", "$certificate\n$NOT_A_CERTIFICATE"),
                Arguments.of(
                    "cut-off certificate after",
                    "$certificate\n-----BEGIN CERTIFICATE-----\nMIIB",
                ),
            )
        }
    }
}
