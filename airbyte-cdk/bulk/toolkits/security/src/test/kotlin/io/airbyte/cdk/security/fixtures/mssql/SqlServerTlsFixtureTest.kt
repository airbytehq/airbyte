/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.mssql

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.SqlServerSlot
import io.airbyte.cdk.security.fixtures.HostPorts
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsProbe
import io.airbyte.cdk.security.fixtures.Verification
import io.airbyte.cdk.security.fixtures.assertPresents
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.stream.Stream
import javax.net.ssl.SSLHandshakeException
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.Container
import org.testcontainers.containers.ExecConfig

/**
 * Proves the SQL Server fixture without a database driver: from inside the container with `sqlcmd`,
 * which verifies the server the way a driver does, and from the host with the TLS client of the JDK
 * behind the first packets of the protocol.
 *
 * The cases run in an order that changes one server setting at a time, because every change
 * restarts the server.
 *
 * The test starts a container, so it has the tag `slow`: `-DskipSlowTests=true` leaves it out.
 */
@Tag("slow")
@Timeout(value = 10, unit = TimeUnit.MINUTES)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class SqlServerTlsFixtureTest {
    @Test
    @Order(1)
    fun newFixtureTakesItsCredentialsOnItsPort() {
        assertNotEquals(SqlServerTlsFixture.SQL_SERVER_PORT, fixture.port)
        assertEquals("sa", fixture.username)
        assertEquals(fixture.database, query("SELECT DB_NAME()", "-d", fixture.database))
        val refused = run(listOf("-C", "-Q", "SELECT 1"), password = "Another-${fixture.password}")
        assertNotEquals(0, refused.exitCode)
        assertTrue(refused.output().contains("Login failed"), refused.output())
        assertFalse(fixture.toString().contains(fixture.password))
    }

    @Test
    @Order(2)
    fun settingsTheServerDoesNotHaveAreRefused() {
        assertThrows(UnsupportedOperationException::class.java) { fixture.tls(ServerTls.OFF) }
        assertThrows(UnsupportedOperationException::class.java) {
            fixture.requireClientCertificate(true)
        }
        fixture.requireClientCertificate(false)
        // Neither call changed the server.
        assertEquals(
            TdsWire.ENCRYPT_NOT_SUPPORTED,
            wire.encryptionAnswer(TdsWire.ENCRYPT_NOT_SUPPORTED),
        )
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("certificatesWithTls")
    @Order(3)
    fun serverPresentsTheChosenCertificate(certificate: ServerCertificate, mode: ServerTls) {
        change("present($certificate)") { fixture.present(certificate) }
        change("tls($mode)") { fixture.tls(mode) }
        val chainVerifies = certificate in CHAIN_VERIFIES
        val hostVerifies = certificate == ServerCertificate.VALID
        val required = mode == ServerTls.REQUIRED

        // From the host: what the server answers to a client that cannot encrypt, and to one that
        // leaves the choice to the server.
        assertEquals(
            if (required) TdsWire.ENCRYPT_REQUIRED else TdsWire.ENCRYPT_NOT_SUPPORTED,
            wire.encryptionAnswer(TdsWire.ENCRYPT_NOT_SUPPORTED),
        )
        assertEquals(
            if (required) TdsWire.ENCRYPT_REQUIRED else TdsWire.ENCRYPT_OFF,
            wire.encryptionAnswer(TdsWire.ENCRYPT_OFF),
        )
        assertEquals(TdsWire.ENCRYPT_ON, wire.encryptionAnswer(TdsWire.ENCRYPT_ON))

        // From the host: the certificate, for a client that verifies nothing, the chain, and the
        // chain with the host name.
        val unverified = TlsProbe(Verification.NONE, null)
        wire.handshake(unverified)
        assertFalse(unverified.clientCertificateRequested)
        assertPresents(certificate, unverified.serverCertificate, authority, fixture.host)

        val chain = TlsProbe(Verification.CHAIN, fixture.trustedCaPem)
        val chainAndHost = TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem)
        if (chainVerifies) {
            wire.handshake(chain)
        } else {
            assertThrows(SSLHandshakeException::class.java) { wire.handshake(chain) }
        }
        if (hostVerifies) {
            for (name in listOf(fixture.host, "localhost", "127.0.0.1")) {
                wire.handshake(chainAndHost, name)
            }
            assertThrows(SSLHandshakeException::class.java) {
                wire.handshake(chainAndHost, "db.invalid")
            }
        } else {
            assertThrows(SSLHandshakeException::class.java) { wire.handshake(chainAndHost) }
        }

        // From inside the container: sqlcmd that encrypts without verification, then with it.
        assertEquals("TRUE", query(fixture.sessionEncryptedQuery, "-N"))
        val verified =
            run(listOf("-N", "-h", "-1", "-W", "-Q", NO_COUNT + fixture.sessionEncryptedQuery))
        if (hostVerifies) {
            assertEquals(0, verified.exitCode) { verified.output() }
            assertEquals("TRUE", verified.stdout.trim())
        } else {
            assertNotEquals(0, verified.exitCode) { verified.output() }
            val reason = VERIFICATION_FAILURE.getValue(certificate)
            assertTrue(verified.output().contains(reason), verified.output())
        }

        // From inside the container: sqlcmd that does not ask for encryption.
        assertEquals(if (required) "TRUE" else "FALSE", query(fixture.sessionEncryptedQuery, "-No"))
    }

    @Test
    @Order(4)
    fun restartKeepsThePortAndTheData() {
        val port = fixture.port
        assertEquals(
            "",
            query(
                "CREATE TABLE kept (id INT); INSERT INTO kept VALUES (42)",
                "-d",
                fixture.database,
            ),
        )
        val restarts: Int = fixture.restarts
        change("present(WRONG_HOST)") { fixture.present(ServerCertificate.WRONG_HOST) }
        assertEquals(restarts + 1, fixture.restarts)
        assertEquals(port, fixture.port)
        assertEquals("42", query("SELECT id FROM kept", "-d", fixture.database))
        val probe = TlsProbe(Verification.NONE, null)
        wire.handshake(probe)
        assertPresents(
            ServerCertificate.WRONG_HOST,
            probe.serverCertificate,
            authority,
            fixture.host,
        )
        // A call that changes nothing does not restart the server.
        fixture.present(ServerCertificate.WRONG_HOST)
        fixture.tls(ServerTls.OFFERED)
        assertEquals(restarts + 1, fixture.restarts)
    }

    @Test
    @Order(5)
    fun runSqlPreparesDataAndChangeDataCapture() {
        assertEquals(
            "",
            fixture.runSql("CREATE TABLE seeded (id INT PRIMARY KEY, name VARCHAR(10))"),
        )
        assertEquals(
            "",
            fixture.runSql(
                "INSERT INTO seeded VALUES (1, 'one')\nINSERT INTO seeded VALUES (2, 'two')",
            ),
        )
        assertEquals("1|one\n2|two", fixture.runSql("SELECT id, name FROM seeded ORDER BY id"))
        assertEquals(fixture.database, fixture.runSql("SELECT DB_NAME()"))
        // A statement that has to be the first of its batch, after a line with GO.
        fixture.runSql("CREATE TABLE first_batch (id INT)\nGO\nCREATE SCHEMA second_batch")
        assertEquals(
            "1",
            fixture.runSql("SELECT COUNT(*) FROM sys.schemas WHERE name = 'second_batch'"),
        )

        // The first statement that the server refuses ends the call; the batches before it stay.
        val error =
            assertThrows(IllegalStateException::class.java) {
                fixture.runSql(
                    "INSERT INTO seeded VALUES (3, 'three')\nGO\n" +
                        "INSERT INTO missing_table VALUES (1)\nGO\n" +
                        "INSERT INTO seeded VALUES (4, 'four')",
                )
            }
        assertTrue(error.message!!.contains("missing_table"), error.message)
        assertFalse(error.message!!.contains(fixture.password))
        assertEquals("3", fixture.runSql("SELECT COUNT(*) FROM seeded"))

        // Change data capture: the agent in the container runs the capture job.
        fixture.runSql(
            "EXEC sys.sp_cdc_enable_db\nGO\n" +
                "EXEC sys.sp_cdc_enable_table @source_schema = 'dbo', " +
                "@source_name = 'seeded', @role_name = NULL",
        )
        fixture.runSql("INSERT INTO seeded VALUES (5, 'five')")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CAPTURE_SECONDS)
        var captured = "0"
        while (captured == "0" && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(CAPTURE_POLL_MILLIS)
            captured = fixture.runSql("SELECT COUNT(*) FROM cdc.dbo_seeded_CT")
        }
        assertEquals("1", captured)
    }

    /** Runs [sql] with the options of the fixture plus [options]; returns the one value. */
    private fun query(sql: String, vararg options: String): String {
        val result = fixture.sqlcmd(NO_COUNT + sql, "-h", "-1", "-W", *options)
        assertEquals(0, result.exitCode) { "sqlcmd ${options.toList()}: ${result.output()}" }
        return result.stdout.trim()
    }

    /**
     * Runs sqlcmd in the container with exactly [options]. Its TLS library reads the trusted CA of
     * the fixture as its file of trusted certificates.
     */
    private fun run(
        options: List<String>,
        password: String = fixture.password,
    ): Container.ExecResult =
        fixture.container.execInContainer(
            ExecConfig.builder()
                .command(
                    arrayOf(SqlServerTlsFixture.SQLCMD, "-S", "localhost", "-U", "sa", "-l", "20") +
                        options,
                )
                .envVars(
                    mapOf(
                        "SQLCMDPASSWORD" to password,
                        "SSL_CERT_FILE" to SqlServerTlsFixture.CA_FILE,
                    ),
                )
                .build(),
        )

    /** sqlcmd writes its results to one stream and its errors to the other. */
    private fun Container.ExecResult.output(): String = stdout + stderr

    private fun change(name: String, change: () -> Unit) {
        val started = System.nanoTime()
        change()
        val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        if (millis >= UNCHANGED_MILLIS) println("TIMING sqlserver $name: $millis ms")
    }

    companion object {
        private const val NO_COUNT = "SET NOCOUNT ON; "
        private const val UNCHANGED_MILLIS = 500L
        private const val CAPTURE_SECONDS = 120L
        private const val CAPTURE_POLL_MILLIS = 500L
        private val CHAIN_VERIFIES = setOf(ServerCertificate.VALID, ServerCertificate.WRONG_HOST)

        /** What the TLS library of sqlcmd reports for a certificate it refuses. */
        private val VERIFICATION_FAILURE =
            mapOf(
                ServerCertificate.WRONG_HOST to "subject name does not match host name",
                ServerCertificate.EXPIRED to "certificate has expired",
                ServerCertificate.OTHER_CA to "unable to get local issuer certificate",
            )

        private val authority = TestCertificateAuthority()
        private lateinit var fixture: SqlServerTlsFixture
        private lateinit var wire: TdsWire
        private var slot: AutoCloseable? = null

        // The wait for the slot is part of this method: another test class may hold it.
        @JvmStatic
        @BeforeAll
        @Timeout(value = 30, unit = TimeUnit.MINUTES)
        fun startServer() {
            slot = SqlServerSlot.acquire()
            val started = System.nanoTime()
            // The first port that the fixture chooses is one that this test holds: the
            // container cannot be bound to it, and the fixture starts on the next port.
            ServerSocket(0).use { held ->
                val ports = ArrayDeque(listOf(held.localPort))
                fixture =
                    SqlServerTlsFixture.start(authority, SqlServerTlsFixture.DEFAULT_IMAGE) {
                        ports.removeFirstOrNull() ?: HostPorts.free()
                    }
                assertTrue(ports.isEmpty())
                assertNotEquals(held.localPort, fixture.port)
            }
            assertEquals(0, fixture.restarts)
            assertEquals(listOf(fixture.clientIdentity), fixture.clientIdentities)
            val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            println("TIMING sqlserver start: $millis ms")
            wire = TdsWire(fixture.host, fixture.port)
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            try {
                if (::fixture.isInitialized) {
                    val id = fixture.container.containerId
                    fixture.close()
                    fixture.close()
                    val left =
                        DockerClientFactory.instance()
                            .client()
                            .listContainersCmd()
                            .withShowAll(true)
                            .withIdFilter(listOf(id))
                            .exec()
                    assertEquals(0, left.size)
                }
            } finally {
                slot?.close()
            }
        }

        /** Each case differs from the one before it in one setting. */
        @JvmStatic
        fun certificatesWithTls(): Stream<Arguments> =
            Stream.of(
                Arguments.of(ServerCertificate.VALID, ServerTls.OFFERED),
                Arguments.of(ServerCertificate.VALID, ServerTls.REQUIRED),
                Arguments.of(ServerCertificate.WRONG_HOST, ServerTls.REQUIRED),
                Arguments.of(ServerCertificate.WRONG_HOST, ServerTls.OFFERED),
                Arguments.of(ServerCertificate.EXPIRED, ServerTls.OFFERED),
                Arguments.of(ServerCertificate.EXPIRED, ServerTls.REQUIRED),
                Arguments.of(ServerCertificate.OTHER_CA, ServerTls.REQUIRED),
                Arguments.of(ServerCertificate.OTHER_CA, ServerTls.OFFERED),
            )
    }
}
