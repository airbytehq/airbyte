/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.postgres

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerIdentities
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import java.time.Duration
import java.util.UUID
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

/**
 * A PostgreSQL server for TLS tests.
 *
 * Every setting changes by a configuration reload, without a restart: one container serves all the
 * cases of a test class, and connections that are open during a change stay open.
 * - [present] points `ssl_cert_file` and `ssl_key_file` at another certificate.
 * - [tls] sets `ssl` and the `pg_hba.conf` rules: `host` for [ServerTls.OFF] and
 *   [ServerTls.OFFERED], `hostssl` alone for [ServerTls.REQUIRED].
 * - [requireClientCertificate] sets `ssl_ca_file` and the `cert` method for TLS connections: the
 *   server then asks for a certificate that [trustedCaPem] signed and whose common name is
 *   [username], and no longer asks for the password on those connections. Plain connections, where
 *   [ServerTls.OFFERED] still allows them, keep the password.
 *
 * [username] is a superuser. The server runs with `wal_level = logical` and accepts replication
 * connections under the same rules. Its data directory is in memory and `fsync` is off.
 *
 * [runSql] runs `psql` in the container over the local socket of the server, which no setting of
 * the fixture changes.
 */
class PostgresTlsFixture
private constructor(
    private val authority: TestCertificateAuthority,
    image: String,
) : TlsDatabaseFixture {
    override val database: String = "tls_fixture"
    override val username: String = "tls_fixture_user"
    override val password: String = "pw-${UUID.randomUUID()}"
    override val trustedCaPem: String = authority.certificatePem
    override val clientIdentity: TestIdentity = authority.client(username)
    override val sessionEncryptedQuery: String =
        "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"

    internal val container: GenericContainer<*> = GenericContainer(DockerImageName.parse(image))

    override val host: String
        get() = container.host

    override val port: Int
        get() = container.getMappedPort(POSTGRES_PORT)

    private var certificate = ServerCertificate.VALID
    private var mode = ServerTls.OFFERED
    private var clientCertificateRequired = false
    private var generation = 0

    private fun startContainer() {
        val identities = ServerIdentities(authority = authority, host = container.host)
        ServerCertificate.entries.forEach {
            val directory = "$DIRECTORY/${ServerIdentities.directory(it)}"
            container.withCopyToContainer(
                Transferable.of(identities[it].chainPem, PUBLIC_FILE),
                "$directory/server.crt",
            )
            container.withCopyToContainer(
                Transferable.of(identities[it].keyPem(), PRIVATE_FILE),
                "$directory/server.key",
            )
        }
        container
            .withCopyToContainer(Transferable.of(trustedCaPem, PUBLIC_FILE), CA_FILE)
            .withCopyToContainer(Transferable.of(serverConfiguration(), PUBLIC_FILE), CONFIG_FILE)
            .withCopyToContainer(Transferable.of(accessRules(), PUBLIC_FILE), HBA_FILE)
            .withEnv("POSTGRES_USER", username)
            .withEnv("POSTGRES_PASSWORD", password)
            .withEnv("POSTGRES_DB", database)
            // Stores the password in the form of the method the access rules name.
            .withEnv("POSTGRES_INITDB_ARGS", "--auth-host=$PASSWORD_METHOD")
            .withEnv("PGDATA", DATA_DIRECTORY)
            .withTmpFs(mapOf(DATA_DIRECTORY to "rw"))
            .withExposedPorts(POSTGRES_PORT)
            // The server reads its key only from a file that its own user owns.
            .withCommand(
                "sh",
                "-c",
                "chown -R postgres $DIRECTORY && " +
                    "exec docker-entrypoint.sh postgres -c config_file=$CONFIG_FILE",
            )
            // Once for the server that initializes the database, once for the final one.
            .waitingFor(
                Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2)
                    .withStartupTimeout(STARTUP_TIMEOUT),
            )
        container.start()
    }

    override fun present(certificate: ServerCertificate) {
        if (certificate == this.certificate) return
        this.certificate = certificate
        reload()
    }

    override fun tls(mode: ServerTls) {
        if (mode == this.mode) return
        this.mode = mode
        reload()
    }

    override fun requireClientCertificate(required: Boolean) {
        if (required == clientCertificateRequired) return
        clientCertificateRequired = required
        reload()
    }

    override fun runSql(sql: String): String {
        container.copyFileToContainer(Transferable.of(sql, PUBLIC_FILE), SCRIPT_FILE)
        val result =
            container.execInContainer(
                "psql",
                "-qAtX",
                "-v",
                "ON_ERROR_STOP=1",
                "-U",
                username,
                "-d",
                database,
                "-f",
                SCRIPT_FILE,
            )
        check(result.exitCode == 0) {
            "The server refused a statement: ${result.stdout}${result.stderr}".trim()
        }
        return result.stdout.trim()
    }

    /** Stops and removes the container. */
    override fun close() {
        container.stop()
    }

    override fun toString(): String =
        "PostgresTlsFixture($certificate, $mode, clientCertificateRequired=$clientCertificateRequired)"

    /**
     * Writes the configuration of the current state and waits until a new session reports its
     * generation: the server process then has applied the files, and it applies them before it
     * accepts the next connection.
     */
    private fun reload() {
        generation++
        container.copyFileToContainer(
            Transferable.of(serverConfiguration(), PUBLIC_FILE),
            CONFIG_FILE,
        )
        container.copyFileToContainer(Transferable.of(accessRules(), PUBLIC_FILE), HBA_FILE)
        val psql = "psql -qAtX -U $username -d $database"
        val script =
            """
            $psql -v ON_ERROR_STOP=1 -c 'SELECT pg_reload_conf()' >/dev/null || exit 1
            attempts=0
            until [ "${'$'}($psql -c 'SHOW $GENERATION_SETTING' 2>/dev/null)" = "$generation" ]; do
              attempts=${'$'}((attempts + 1))
              [ "${'$'}attempts" -ge $RELOAD_ATTEMPTS ] && exit 2
              sleep 0.05
            done
            """
                .trimIndent()
        val result = container.execInContainer("sh", "-c", script)
        check(result.exitCode == 0) {
            "The server did not apply generation $generation of its configuration " +
                "(exit code ${result.exitCode}): ${result.stderr}"
        }
    }

    private fun serverConfiguration(): String {
        val directory = "$DIRECTORY/${ServerIdentities.directory(certificate)}"
        return """
            listen_addresses = '*'
            hba_file = '$HBA_FILE'
            wal_level = logical
            fsync = off
            synchronous_commit = off
            full_page_writes = off
            ssl = ${if (mode == ServerTls.OFF) "off" else "on"}
            ssl_cert_file = '$directory/server.crt'
            ssl_key_file = '$directory/server.key'
            ssl_ca_file = '${if (clientCertificateRequired) CA_FILE else ""}'
            $GENERATION_SETTING = '$generation'
            """
            .trimIndent() + "\n"
    }

    /** The first rule that matches a connection decides; a connection without a rule is refused. */
    private fun accessRules(): String {
        val rules = mutableListOf("local all all trust")
        val tlsMethod = if (clientCertificateRequired) "cert" else PASSWORD_METHOD
        when (mode) {
            ServerTls.OFF -> rules += remoteRule("host", PASSWORD_METHOD)
            ServerTls.OFFERED -> {
                rules += remoteRule("hostssl", tlsMethod)
                rules += remoteRule("hostnossl", PASSWORD_METHOD)
            }
            ServerTls.REQUIRED -> rules += remoteRule("hostssl", tlsMethod)
        }
        return rules.joinToString("\n", postfix = "\n")
    }

    private fun remoteRule(type: String, method: String): String =
        "$type all,replication all all $method"

    companion object {
        const val DEFAULT_IMAGE: String = "postgres:16-alpine"

        /**
         * Starts a server whose certificates [authority] signs.
         *
         * @param image an official `postgres` image, version 13 or later.
         */
        fun start(
            authority: TestCertificateAuthority = TestCertificateAuthority(),
            image: String = DEFAULT_IMAGE,
        ): PostgresTlsFixture {
            val fixture = PostgresTlsFixture(authority, image)
            try {
                fixture.startContainer()
            } catch (e: RuntimeException) {
                fixture.close()
                throw e
            }
            return fixture
        }

        internal const val POSTGRES_PORT = 5432
        internal const val DIRECTORY = "/tls-fixture"
        internal const val CA_FILE = "$DIRECTORY/ca.crt"
        private const val CONFIG_FILE = "$DIRECTORY/postgresql.conf"
        private const val HBA_FILE = "$DIRECTORY/pg_hba.conf"
        private const val SCRIPT_FILE = "/tmp/tls-fixture-run.sql"
        private const val DATA_DIRECTORY = "/tls-fixture-data"
        private const val GENERATION_SETTING = "tls_fixture.generation"
        private const val PASSWORD_METHOD = "scram-sha-256"
        private const val PUBLIC_FILE = 0b110_100_100
        private const val PRIVATE_FILE = 0b110_000_000
        private const val RELOAD_ATTEMPTS = 200
        private val STARTUP_TIMEOUT: Duration = Duration.ofMinutes(2)
    }
}
