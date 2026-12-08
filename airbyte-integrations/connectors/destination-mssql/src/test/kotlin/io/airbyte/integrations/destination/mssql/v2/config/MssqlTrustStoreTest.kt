/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import com.microsoft.sqlserver.jdbc.SQLServerDataSource
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.createTunnelSession
import io.airbyte.cdk.util.Jsons
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.verify
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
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
}
