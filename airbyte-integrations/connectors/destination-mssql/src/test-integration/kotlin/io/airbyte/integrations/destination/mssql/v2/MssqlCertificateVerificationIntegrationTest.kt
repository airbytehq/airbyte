/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2

import com.microsoft.sqlserver.jdbc.SQLServerException
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.destination.mssql.v2.config.EncryptedVerify
import io.airbyte.integrations.destination.mssql.v2.config.InsertLoadTypeConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLConfigurationFactory
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLLoadTypeConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLSpecification
import io.airbyte.integrations.destination.mssql.v2.config.toSQLServerDataSource
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.testcontainers.containers.MSSQLServerContainer
import org.testcontainers.containers.MSSQLServerContainer.MS_SQL_SERVER_PORT
import org.testcontainers.images.builder.Transferable

/** Runs against a server whose certificate no public certificate authority signed. */
class MssqlCertificateVerificationIntegrationTest {
    @Test
    fun `verifies the server with the configured certificate`() {
        assertEquals("TRUE", encryptOption(EncryptedVerify(HOST_NAME, serverCertificate)))
    }

    /** source-mssql accepts this value: it reads the first certificate and ignores the rest. */
    @Test
    fun `verifies the server with a certificate followed by other content`() {
        val value =
            "$serverCertificate\n-----BEGIN OTHER-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END OTHER-----\n"
        assertEquals("TRUE", encryptOption(EncryptedVerify(HOST_NAME, value)))
    }

    @Test
    fun `ignores saved trust store settings`() {
        val sslMethod =
            EncryptedVerify(
                trustStoreName = "saved-name",
                trustStorePassword = "saved-password",
                hostNameInCertificate = HOST_NAME,
                certificate = serverCertificate,
            )
        assertEquals("TRUE", encryptOption(sslMethod))
    }

    @Test
    fun `connects with a saved configuration that carries the hidden trust store settings`() {
        val json =
            Jsons.writeValueAsString(
                mapOf(
                    "host" to container.host,
                    "port" to container.getMappedPort(MS_SQL_SERVER_PORT),
                    "database" to "master",
                    "schema" to "dbo",
                    "user" to container.username,
                    "password" to container.password,
                    "jdbc_url_params" to "loginTimeout=30",
                    "ssl_method" to
                        mapOf(
                            "name" to "encrypted_verify_certificate",
                            "trustStoreName" to "saved-name",
                            "trustStorePassword" to "saved-password",
                            "hostNameInCertificate" to HOST_NAME,
                            "certificate" to serverCertificate,
                        ),
                    "load_type" to mapOf("load_type" to "INSERT"),
                ),
            )
        val specification =
            ValidatedJsonUtils.parseUnvalidated(json, MSSQLSpecification::class.java)
        val configuration = MSSQLConfigurationFactory().makeWithoutExceptionHandling(specification)
        assertEquals("TRUE", encryptOption(configuration))
    }

    /** The data source settings win over the URL, so the driver opens the generated store. */
    @Test
    fun `the certificate wins over trust store settings in JDBC URL Params`() {
        val sslMethod =
            EncryptedVerify(
                trustStorePassword = "saved-password",
                hostNameInCertificate = HOST_NAME,
                certificate = serverCertificate,
            )
        assertEquals(
            "TRUE",
            encryptOption(sslMethod, "loginTimeout=30;trustStoreType=JKS;trustStorePassword=x"),
        )
    }

    @Test
    fun `rejects JDBC URL Params that name a file`() {
        val parameters =
            listOf(
                "trustStore=/tmp/store.p12",
                "TRUSTSTORE=/tmp/store.p12",
                "serverCertificate=/tmp/server.pem",
                "clientCertificate=/tmp/client.pem",
                "clientKey=/tmp/client.key",
                "keyStoreLocation=/tmp/keys.jks",
            )
        for (parameter in parameters) {
            for (sslMethod in verifyMethodsWithAndWithoutCertificate()) {
                val error =
                    assertThrows<ConfigErrorException> {
                        encryptOption(sslMethod, "loginTimeout=30;$parameter")
                    }
                val key = parameter.substringBefore('=')
                val expected =
                    "JDBC parameter '$key' is not supported, because it names a file on the " +
                        "connector's file system."
                if (key.equals("trustStore", ignoreCase = true)) {
                    assertEquals(
                        "$expected To verify the server with your own certificate, set SSL " +
                            "Method to Encrypted (verify certificate) and paste the certificate " +
                            "into Certificate.",
                        error.message,
                    )
                } else {
                    assertEquals(expected, error.message)
                }
            }
        }
    }

    /** This key store authentication reads a key store file. */
    @Test
    fun `rejects the key store authentication that needs a key store file`() {
        for (sslMethod in verifyMethodsWithAndWithoutCertificate()) {
            val error =
                assertThrows<ConfigErrorException> {
                    encryptOption(
                        sslMethod,
                        "loginTimeout=30;keyStoreAuthentication=JavaKeyStorePassword;keyStoreSecret=x",
                    )
                }
            assertEquals(
                "JDBC parameter 'keyStoreAuthentication' has an unsupported value.",
                error.message,
            )
        }
    }

    /** The saved password does not reach Java's own trust store, which it could not open. */
    @Test
    fun `a saved trust store password alone does not change the verification`() {
        val sslMethod =
            EncryptedVerify(
                trustStoreName = "saved-name",
                trustStorePassword = "saved-password",
                hostNameInCertificate = HOST_NAME,
            )
        val error = assertThrows<SQLServerException> { encryptOption(sslMethod) }
        assertTrue(error.message!!.contains("PKIX path building failed"), error.message)
    }

    @Test
    fun `rejects the server without its certificate`() {
        val error =
            assertThrows<SQLServerException> {
                encryptOption(EncryptedVerify(hostNameInCertificate = HOST_NAME))
            }
        assertTrue(error.message!!.contains("PKIX path building failed"), error.message)
    }

    @Test
    fun `rejects the server with another certificate`() {
        val error =
            assertThrows<SQLServerException> {
                encryptOption(EncryptedVerify(HOST_NAME, otherCertificate))
            }
        // The other certificate has the same subject, so the server's signature does not match.
        assertTrue(error.message!!.contains("PKIX path validation failed"), error.message)
    }

    @Test
    fun `rejects the server under another host name`() {
        val error =
            assertThrows<SQLServerException> {
                encryptOption(EncryptedVerify("other.example.com", serverCertificate))
            }
        assertTrue(error.message!!.contains("other.example.com"), error.message)
    }

    private fun EncryptedVerify(hostName: String, certificate: String) =
        EncryptedVerify(hostNameInCertificate = hostName, certificate = certificate)

    private fun verifyMethodsWithAndWithoutCertificate() =
        listOf(
            EncryptedVerify(HOST_NAME, serverCertificate),
            EncryptedVerify(hostNameInCertificate = HOST_NAME),
        )

    private fun encryptOption(
        sslMethod: EncryptedVerify,
        jdbcUrlParams: String = "loginTimeout=30",
    ): String {
        val configuration =
            MSSQLConfiguration(
                host = container.host,
                port = container.getMappedPort(MS_SQL_SERVER_PORT),
                database = "master",
                schema = "dbo",
                user = container.username,
                password = container.password,
                jdbcUrlParams = jdbcUrlParams,
                sslMethod = sslMethod,
                ssh = null,
                mssqlLoadTypeConfiguration =
                    MSSQLLoadTypeConfiguration(InsertLoadTypeConfiguration()),
            )
        return encryptOption(configuration)
    }

    private fun encryptOption(configuration: MSSQLConfiguration): String {
        configuration.toSQLServerDataSource().connection.use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT encrypt_option FROM sys.dm_exec_connections WHERE session_id = @@SPID",
                    )
                    .use { result ->
                        check(result.next())
                        return result.getString(1)
                    }
            }
        }
    }

    companion object {
        private const val HOST_NAME = "db.test.example"
        private const val TLS_DIRECTORY = "/var/opt/mssql/tls"

        private lateinit var serverCertificate: String
        private lateinit var otherCertificate: String
        private lateinit var container: MSSQLServerContainer<*>

        @JvmStatic
        @BeforeAll
        fun startServer() {
            val server = generateKeyPair(HOST_NAME)
            serverCertificate = server.certificate
            otherCertificate = generateKeyPair(HOST_NAME).certificate
            container =
                MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense()
            container.withCopyToContainer(
                Transferable.of(server.certificate, 0b100_100_100),
                "$TLS_DIRECTORY/server.pem",
            )
            container.withCopyToContainer(
                Transferable.of(server.privateKey, 0b100_100_100),
                "$TLS_DIRECTORY/server.key",
            )
            container.withCopyToContainer(
                Transferable.of(
                    """
                    [network]
                    tlscert = $TLS_DIRECTORY/server.pem
                    tlskey = $TLS_DIRECTORY/server.key
                    tlsprotocols = 1.2
                    """
                        .trimIndent() + "\n",
                    0b110_100_100,
                ),
                "/var/opt/mssql/mssql.conf",
            )
            container.start()
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            if (::container.isInitialized) container.stop()
        }

        private class KeyPairPem(val certificate: String, val privateKey: String)

        /** Uses the JDK's keytool, so the test needs no key material in the repository. */
        private fun generateKeyPair(hostName: String): KeyPairPem {
            val directory = Files.createTempDirectory("mssql-tls")
            val store = directory.resolve("server.p12")
            val storePassword = "test-only-store"
            val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
            val process =
                ProcessBuilder(
                        keytool,
                        "-genkeypair",
                        "-alias",
                        "server",
                        "-keyalg",
                        "RSA",
                        "-keysize",
                        "2048",
                        "-validity",
                        "30",
                        "-dname",
                        "CN=$hostName",
                        "-ext",
                        "SAN=dns:$hostName",
                        "-storetype",
                        "PKCS12",
                        "-keystore",
                        store.toString(),
                        "-storepass",
                        storePassword,
                    )
                    .redirectErrorStream(true)
                    .start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { output }

            val keyStore = KeyStore.getInstance("PKCS12")
            Files.newInputStream(store).use { keyStore.load(it, storePassword.toCharArray()) }
            val certificate = keyStore.getCertificate("server").encoded
            val privateKey = keyStore.getKey("server", storePassword.toCharArray()).encoded
            directory.toFile().deleteRecursively()
            return KeyPairPem(pem("CERTIFICATE", certificate), pem("PRIVATE KEY", privateKey))
        }

        private fun pem(label: String, content: ByteArray): String =
            "-----BEGIN $label-----\n" +
                Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(content) +
                "\n-----END $label-----\n"
    }
}
