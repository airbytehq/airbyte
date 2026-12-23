/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.postgres

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsProbe
import io.airbyte.cdk.security.fixtures.Verification
import io.airbyte.cdk.security.fixtures.assertPresents
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.stream.Stream
import javax.net.ssl.SSLHandshakeException
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.Container
import org.testcontainers.containers.ExecConfig
import org.testcontainers.images.builder.Transferable

/**
 * Proves the PostgreSQL fixture without a database driver: from inside the container with `psql`,
 * which verifies the server the way a driver does, and from the host with the TLS client of the JDK
 * behind the first messages of the protocol.
 *
 * The test starts a container, so it has the tag `slow`: `-DskipSlowTests=true` leaves it out.
 */
@Tag("slow")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class PostgresTlsFixtureTest {
    @BeforeEach
    fun defaultSettings() {
        fixture.present(ServerCertificate.VALID)
        fixture.tls(ServerTls.OFFERED)
        fixture.requireClientCertificate(false)
    }

    @Test
    fun newFixtureTakesItsCredentialsOnARandomPort() {
        assertNotEquals(PostgresTlsFixture.POSTGRES_PORT, fixture.port)
        assertEquals(PostgresWire.Reply('R', SCRAM, null), startPlain())
        assertTrue(wire.serverTakesTls())
        assertEquals("1", psql("sslmode=disable", "SELECT 1"))
        assertPsqlFails("sslmode=disable", "password authentication failed", password = "another")
        assertEquals("on", psql("sslmode=disable", "SHOW ssl"))
        assertEquals("logical", psql("sslmode=disable", "SHOW wal_level"))
        assertFalse(fixture.toString().contains(fixture.password))
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("certificatesWithTls")
    fun serverPresentsTheChosenCertificate(certificate: ServerCertificate, mode: ServerTls) {
        fixture.present(certificate)
        fixture.tls(mode)
        val chainVerifies = certificate in CHAIN_VERIFIES
        val hostVerifies = certificate == ServerCertificate.VALID

        // From the host: a client that verifies nothing connects and sees the certificate.
        val unverified = TlsProbe(Verification.NONE, null)
        assertEquals(
            SCRAM,
            wire.startTls(unverified, fixture.username, fixture.database).authentication,
        )
        assertFalse(unverified.clientCertificateRequested)
        assertIs(certificate, unverified)

        // From the host: a client that verifies the chain, then also the host name.
        val chain = TlsProbe(Verification.CHAIN, fixture.trustedCaPem)
        val chainAndHost = TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem)
        if (chainVerifies) {
            wire.startTls(chain, fixture.username, fixture.database)
        } else {
            assertThrows(SSLHandshakeException::class.java) {
                wire.startTls(chain, fixture.username, fixture.database)
            }
        }
        if (hostVerifies) {
            for (name in listOf(fixture.host, "localhost", "127.0.0.1")) {
                wire.startTls(chainAndHost, fixture.username, fixture.database, name)
            }
            assertThrows(SSLHandshakeException::class.java) {
                wire.startTls(chainAndHost, fixture.username, fixture.database, "db.invalid")
            }
        } else {
            assertThrows(SSLHandshakeException::class.java) {
                wire.startTls(chainAndHost, fixture.username, fixture.database)
            }
        }

        // From inside the container: psql in the modes of a driver.
        assertEquals("t", psql("sslmode=require", fixture.sessionEncryptedQuery))
        assertEquals("t", psql("sslmode=prefer", fixture.sessionEncryptedQuery))
        if (chainVerifies) {
            assertEquals("t", psql("sslmode=verify-ca $ROOT", fixture.sessionEncryptedQuery))
        } else {
            assertPsqlFails("sslmode=verify-ca $ROOT", "certificate verify failed")
        }
        when {
            hostVerifies ->
                assertEquals("t", psql("sslmode=verify-full $ROOT", fixture.sessionEncryptedQuery))
            chainVerifies ->
                assertPsqlFails("sslmode=verify-full $ROOT", "does not match host name")
            else -> assertPsqlFails("sslmode=verify-full $ROOT", "certificate verify failed")
        }

        // Plain connections, from the host and from inside the container.
        if (mode == ServerTls.OFFERED) {
            assertEquals(PostgresWire.Reply('R', SCRAM, null), startPlain())
            assertEquals("f", psql("sslmode=disable", fixture.sessionEncryptedQuery))
            assertEquals("f", psql("sslmode=allow", fixture.sessionEncryptedQuery))
        } else {
            assertTrue(startPlain().error!!.contains(NO_RULE), "${startPlain()}")
            assertPsqlFails("sslmode=disable", NO_RULE)
            assertEquals("t", psql("sslmode=allow", fixture.sessionEncryptedQuery))
        }
    }

    @ParameterizedTest
    @EnumSource(ServerCertificate::class)
    fun serverWithoutTlsRefusesTheHandshake(certificate: ServerCertificate) {
        fixture.present(certificate)
        fixture.tls(ServerTls.OFF)

        assertFalse(wire.serverTakesTls())
        assertEquals(PostgresWire.Reply('R', SCRAM, null), startPlain())
        assertEquals("off", psql("sslmode=disable", "SHOW ssl"))
        assertEquals("f", psql("sslmode=disable", fixture.sessionEncryptedQuery))
        assertEquals("f", psql("sslmode=prefer", fixture.sessionEncryptedQuery))
        for (mode in listOf("require", "verify-ca $ROOT", "verify-full $ROOT")) {
            assertPsqlFails("sslmode=$mode", "server does not support SSL")
        }

        fixture.tls(ServerTls.OFFERED)
        assertTrue(wire.serverTakesTls())
        assertEquals("t", psql("sslmode=require", fixture.sessionEncryptedQuery))
    }

    @ParameterizedTest
    @EnumSource(ServerTls::class, names = ["OFFERED", "REQUIRED"])
    fun serverDemandsAClientCertificateWhenToldTo(mode: ServerTls) {
        fixture.tls(mode)
        fixture.requireClientCertificate(true)

        // Without a certificate the handshake completes and the server refuses the session.
        val none = TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem)
        val refused = wire.startTls(none, fixture.username, fixture.database)
        assertTrue(none.clientCertificateRequested)
        assertTrue(refused.error!!.contains("requires a valid client certificate"), "$refused")

        // With the identity of the fixture the server asks for nothing else.
        val known =
            TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem, fixture.clientIdentity)
        assertEquals(
            PostgresWire.Reply('R', AUTHENTICATED, null),
            wire.startTls(known, fixture.username, fixture.database),
        )
        assertTrue(known.clientCertificateRequested)

        // A certificate of the trusted CA for another user, and one of another CA.
        val otherUser = TlsProbe(Verification.NONE, null, authority.client("another_user"))
        val otherUserReply = wire.startTls(otherUser, fixture.username, fixture.database)
        assertTrue(
            otherUserReply.error!!.contains("certificate authentication failed"),
            "$otherUserReply",
        )
        val stranger =
            TlsProbe(Verification.NONE, null, TestCertificateAuthority().client(fixture.username))
        assertThrows(IOException::class.java) {
            wire.startTls(stranger, fixture.username, fixture.database)
        }

        // psql, with and without the identity.
        val identity = installClient("fixture-client", fixture.clientIdentity)
        assertEquals(
            "t",
            psql("sslmode=verify-full $ROOT $identity", fixture.sessionEncryptedQuery),
        )
        assertPsqlFails("sslmode=verify-full $ROOT", "requires a valid client certificate")

        // Plain connections follow the TLS mode alone and keep the password.
        if (mode == ServerTls.OFFERED) {
            assertEquals(PostgresWire.Reply('R', SCRAM, null), startPlain())
            assertEquals("f", psql("sslmode=disable", fixture.sessionEncryptedQuery))
        } else {
            assertTrue(startPlain().error!!.contains(NO_RULE))
            assertPsqlFails("sslmode=disable", NO_RULE)
        }

        fixture.requireClientCertificate(false)
        val after = TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem)
        assertEquals(SCRAM, wire.startTls(after, fixture.username, fixture.database).authentication)
        assertFalse(after.clientCertificateRequested)
        assertEquals("t", psql("sslmode=verify-full $ROOT", fixture.sessionEncryptedQuery))
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("clientKeyForms")
    fun serverAcceptsAClientKeyInEveryForm(algorithm: KeyAlgorithm, format: KeyFormat) {
        fixture.tls(ServerTls.REQUIRED)
        fixture.requireClientCertificate(true)
        val client = authority.client(fixture.username, algorithm)
        val passphrase = if (format.encrypted) PASSPHRASE else null
        val identity = installClient("$algorithm-$format".lowercase(), client, format, passphrase)

        val unlock = if (passphrase == null) "" else "sslpassword='$passphrase'"
        assertEquals(
            "t",
            psql("sslmode=verify-full $ROOT $identity $unlock", fixture.sessionEncryptedQuery),
        )
        if (passphrase != null) {
            // The key is the only way in, and it opens with its passphrase alone.
            val failure =
                psqlResult("sslmode=verify-full $ROOT $identity sslpassword='another'", "SELECT 1")
            assertNotEquals(0, failure.exitCode)
        }
    }

    @Test
    fun serverAcceptsEachClientIdentityOfTheFixture() {
        assertEquals(
            listOf(KeyAlgorithm.EC_P256, KeyAlgorithm.RSA_2048, KeyAlgorithm.ED25519),
            fixture.clientIdentities.map { it.algorithm },
        )
        assertSame(fixture.clientIdentities.first(), fixture.clientIdentity)
        fixture.tls(ServerTls.REQUIRED)
        fixture.requireClientCertificate(true)

        for (identity in fixture.clientIdentities) {
            val probe = TlsProbe(Verification.CHAIN_AND_HOST, fixture.trustedCaPem, identity)
            assertEquals(
                PostgresWire.Reply('R', AUTHENTICATED, null),
                wire.startTls(probe, fixture.username, fixture.database),
                "${identity.algorithm}",
            )
            assertTrue(probe.clientCertificateRequested)
        }
    }

    @Test
    fun aFixtureOfAnIntermediateAuthorityIsTrustedThroughItsRoot() {
        val issuing = authority.intermediate("Issuing CA")
        PostgresTlsFixture.start(issuing).use { other ->
            assertEquals(authority.certificatePem, other.trustedCaPem)
            assertNotEquals(issuing.certificatePem, other.trustedCaPem)
            other.tls(ServerTls.REQUIRED)
            other.requireClientCertificate(true)

            // The TLS client of the JDK, with the root alone as its trust anchor.
            val probe =
                TlsProbe(Verification.CHAIN_AND_HOST, other.trustedCaPem, other.clientIdentity)
            assertEquals(
                PostgresWire.Reply('R', AUTHENTICATED, null),
                PostgresWire(other.host, other.port)
                    .startTls(probe, other.username, other.database),
            )
            assertPresents(ServerCertificate.VALID, probe.serverCertificate, issuing, other.host)

            // psql, whose TLS library wants a chain that ends at a self-signed certificate.
            val identity = installClient("intermediate-client", other.clientIdentity, on = other)
            val verified =
                psqlResult(
                    "sslmode=verify-full $ROOT $identity",
                    other.sessionEncryptedQuery,
                    on = other,
                )
            assertEquals(0, verified.exitCode) { verified.stdout + verified.stderr }
            assertEquals("t", verified.stdout.trim())
        }
    }

    @Test
    fun aFileThatTheServerRefusesFailsTheChangeAndKeepsTheEarlierSetting() {
        PostgresTlsFixture.start(authority).use { other ->
            val otherWire = PostgresWire(other.host, other.port)
            val directory = "${PostgresTlsFixture.DIRECTORY}/expired"
            other.container.copyFileToContainer(
                Transferable.of("not a certificate\n", 0b110_100_100),
                "$directory/server.crt",
            )

            val refused =
                assertThrows(IllegalStateException::class.java) {
                    other.present(ServerCertificate.EXPIRED)
                }
            assertTrue(refused.message!!.contains("keeps its earlier setting"), refused.message)
            assertTrue(refused.message!!.contains("could not load"), refused.message)

            // The server presents the certificate it had, and the fixture says the same.
            val probe = TlsProbe(Verification.CHAIN_AND_HOST, other.trustedCaPem)
            assertEquals(
                SCRAM,
                otherWire.startTls(probe, other.username, other.database).authentication,
            )
            assertPresents(ServerCertificate.VALID, probe.serverCertificate, authority, other.host)
            assertTrue(other.toString().contains("VALID"), other.toString())

            // A later change that the server can apply goes through.
            other.present(ServerCertificate.WRONG_HOST)
            val after = TlsProbe(Verification.NONE, null)
            otherWire.startTls(after, other.username, other.database)
            assertPresents(
                ServerCertificate.WRONG_HOST,
                after.serverCertificate,
                authority,
                other.host,
            )
        }
    }

    @Test
    fun replicationConnectionsFollowTheSameRules() {
        fixture.tls(ServerTls.REQUIRED)
        val identified = psql("sslmode=verify-full $ROOT replication=database", "IDENTIFY_SYSTEM")
        assertTrue(identified.endsWith("|${fixture.database}"), identified)
        assertPsqlFails("sslmode=disable replication=database", NO_RULE)
    }

    @Test
    fun runSqlPreparesDataWhateverTheServerDemands() {
        fixture.present(ServerCertificate.OTHER_CA)
        fixture.tls(ServerTls.REQUIRED)
        fixture.requireClientCertificate(true)

        assertEquals("", fixture.runSql("CREATE TABLE seeded (id INT PRIMARY KEY, name TEXT)"))
        assertEquals(
            "",
            fixture.runSql(
                "INSERT INTO seeded VALUES (1, 'one');\nINSERT INTO seeded VALUES (2, 'two');",
            ),
        )
        assertEquals("1|one\n2|two", fixture.runSql("SELECT id, name FROM seeded ORDER BY id"))
        assertEquals(fixture.database, fixture.runSql("SELECT current_database()"))
        assertEquals(fixture.username, fixture.runSql("SELECT current_user"))

        // What a read of the changes of a table needs.
        fixture.runSql("CREATE PUBLICATION seeded_publication FOR TABLE seeded")
        assertEquals(
            "seeded_slot",
            fixture.runSql(
                "SELECT slot_name FROM pg_create_logical_replication_slot('seeded_slot', 'pgoutput')",
            ),
        )

        // The first statement that the server refuses ends the call; the ones before it stay.
        val error =
            assertThrows(IllegalStateException::class.java) {
                fixture.runSql(
                    "INSERT INTO seeded VALUES (3, 'three');\n" +
                        "INSERT INTO missing_table VALUES (1);\n" +
                        "INSERT INTO seeded VALUES (4, 'four');",
                )
            }
        assertTrue(error.message!!.contains("missing_table"), error.message)
        assertFalse(error.message!!.contains(fixture.password))
        assertEquals("3", fixture.runSql("SELECT count(*) FROM seeded"))

        fixture.runSql(
            "SELECT pg_drop_replication_slot('seeded_slot');\n" +
                "DROP PUBLICATION seeded_publication;\nDROP TABLE seeded;",
        )
    }

    @Test
    fun everyChangeAppliesToTheNextConnection() {
        var changes = 0
        var nanos = 0L
        fun timed(change: () -> Unit) {
            val started = System.nanoTime()
            change()
            nanos += System.nanoTime() - started
            changes++
        }
        repeat(SWAP_ROUNDS) {
            for (certificate in listOf(ServerCertificate.EXPIRED, ServerCertificate.VALID)) {
                timed { fixture.present(certificate) }
                // No wait between the change and the connection.
                val probe = TlsProbe(Verification.NONE, null)
                wire.startTls(probe, fixture.username, fixture.database)
                assertIs(certificate, probe)
            }
            timed { fixture.tls(ServerTls.OFF) }
            assertFalse(wire.serverTakesTls())
            timed { fixture.tls(ServerTls.OFFERED) }
            assertTrue(wire.serverTakesTls())
            timed { fixture.requireClientCertificate(true) }
            val probe = TlsProbe(Verification.NONE, null)
            wire.startTls(probe, fixture.username, fixture.database)
            assertTrue(probe.clientCertificateRequested)
            timed { fixture.requireClientCertificate(false) }
        }
        val millis = TimeUnit.NANOSECONDS.toMillis(nanos) / changes
        println("TIMING postgres change of a setting: $millis ms (mean of $changes)")
    }

    @Test
    fun closeRemovesTheContainer() {
        val started = System.nanoTime()
        val second = PostgresTlsFixture.start()
        val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        println("TIMING postgres start: $millis ms (second container)")
        val id = second.container.containerId
        try {
            assertNotEquals(fixture.port, second.port)
            assertNotEquals(fixture.password, second.password)
            assertNotEquals(fixture.trustedCaPem, second.trustedCaPem)
            assertTrue(PostgresWire(second.host, second.port).serverTakesTls())
            assertEquals(listOf(id), containersWithId(id))
        } finally {
            second.close()
        }
        assertEquals(emptyList<String>(), containersWithId(id))
        second.close()
    }

    private fun startPlain(): PostgresWire.Reply =
        wire.startPlain(fixture.username, fixture.database)

    private fun assertIs(expected: ServerCertificate, probe: TlsProbe) =
        assertPresents(expected, probe.serverCertificate, authority, fixture.host)

    /** Puts [identity] where psql in the container reads it; returns the connection keywords. */
    private fun installClient(
        name: String,
        identity: TestIdentity,
        format: KeyFormat = KeyFormat.PKCS8,
        passphrase: String? = null,
        on: PostgresTlsFixture = fixture,
    ): String {
        val certificate = "/tmp/$name.crt"
        val key = "/tmp/$name.key"
        on.container.copyFileToContainer(
            Transferable.of(identity.chainPem, 0b110_100_100),
            certificate,
        )
        on.container.copyFileToContainer(
            Transferable.of(identity.keyPem(format, passphrase), 0b110_000_000),
            key,
        )
        return "sslcert=$certificate sslkey=$key"
    }

    private fun psql(keywords: String, sql: String): String {
        val result = psqlResult(keywords, sql)
        assertEquals(0, result.exitCode) { "psql $keywords: ${result.stderr}" }
        return result.stdout.trim()
    }

    private fun assertPsqlFails(
        keywords: String,
        message: String,
        password: String = fixture.password,
    ) {
        val result = psqlResult(keywords, "SELECT 1", password)
        assertNotEquals(0, result.exitCode) { "psql $keywords: ${result.stdout}" }
        assertTrue(result.stderr.contains(message)) { "psql $keywords: ${result.stderr}" }
    }

    /** Runs psql inside the container, over TCP to the port the server listens on. */
    private fun psqlResult(
        keywords: String,
        sql: String,
        password: String? = null,
        on: PostgresTlsFixture = fixture,
    ): Container.ExecResult {
        val connection =
            "host=localhost port=${PostgresTlsFixture.POSTGRES_PORT} dbname=${on.database} " +
                "user=${on.username} connect_timeout=10 $keywords"
        return on.container.execInContainer(
            ExecConfig.builder()
                .command(
                    arrayOf("psql", "-qAtX", "-v", "ON_ERROR_STOP=1", "-d", connection, "-c", sql),
                )
                .envVars(mapOf("PGPASSWORD" to (password ?: on.password)))
                .build(),
        )
    }

    companion object {
        private const val SCRAM = 10

        /** How the server refuses a connection that none of its access rules takes. */
        private const val NO_RULE = "no pg_hba.conf entry"
        private const val AUTHENTICATED = 0
        private const val SWAP_ROUNDS = 5
        private const val PASSPHRASE = "pässphrase-ключ-鍵"
        private const val ROOT = "sslrootcert=${PostgresTlsFixture.CA_FILE}"
        private val CHAIN_VERIFIES = setOf(ServerCertificate.VALID, ServerCertificate.WRONG_HOST)

        private val authority = TestCertificateAuthority()
        private lateinit var fixture: PostgresTlsFixture
        private lateinit var wire: PostgresWire

        // The image may have to be pulled: the timeout of the class is not that of this method.
        @JvmStatic
        @BeforeAll
        @Timeout(value = 5, unit = TimeUnit.MINUTES)
        fun startServer() {
            val started = System.nanoTime()
            fixture = PostgresTlsFixture.start(authority)
            val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            println("TIMING postgres start: $millis ms (first container of the JVM)")
            wire = PostgresWire(fixture.host, fixture.port)
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            if (::fixture.isInitialized) {
                val id = fixture.container.containerId
                fixture.close()
                assertEquals(emptyList<String>(), containersWithId(id))
            }
        }

        private fun containersWithId(id: String): List<String> =
            DockerClientFactory.instance()
                .client()
                .listContainersCmd()
                .withShowAll(true)
                .withIdFilter(listOf(id))
                .exec()
                .map { it.id }

        @JvmStatic
        fun certificatesWithTls(): Stream<Arguments> =
            ServerCertificate.entries
                .flatMap {
                    listOf(
                        Arguments.of(it, ServerTls.OFFERED),
                        Arguments.of(it, ServerTls.REQUIRED),
                    )
                }
                .stream()

        @JvmStatic
        fun clientKeyForms(): Stream<Arguments> =
            KeyAlgorithm.entries
                .flatMap { algorithm ->
                    KeyFormat.entries
                        .filter { it.supports(algorithm) }
                        .map { Arguments.of(algorithm, it) }
                }
                .stream()
    }
}
