/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures.mssql

import com.github.dockerjava.api.model.ExposedPort
import com.github.dockerjava.api.model.PortBinding
import com.github.dockerjava.api.model.Ports
import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.fixtures.HostPorts
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerIdentities
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import java.time.Duration
import java.util.UUID
import org.testcontainers.containers.Container
import org.testcontainers.containers.ExecConfig
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

/**
 * A SQL Server for TLS tests.
 *
 * The server reads its TLS settings from `mssql.conf` when it starts, so [present] and [tls] write
 * that file and restart the server in its container. The host port and the data stay the same;
 * every open connection is closed, and a change takes several seconds. A test class that orders its
 * cases by server setting restarts least.
 * - [present] sets `network.tlscert` and `network.tlskey`. The certificates have RSA keys.
 * - [tls] sets `network.forceencryption`: 0 for [ServerTls.OFFERED], 1 for [ServerTls.REQUIRED].
 *   [ServerTls.OFF] is not available: SQL Server always takes TLS, with a certificate that it
 *   creates itself when none is configured.
 * - The server has no client certificates: [requireClientCertificate] accepts `false` only, and the
 *   server never asks for [clientIdentity].
 *
 * [username] is `sa`. [sessionEncryptedQuery] returns the text `TRUE` or `FALSE`. The fixture sets
 * `ACCEPT_EULA=Y` in the container, as the image demands; the image runs the Developer edition
 * unless told otherwise. The server needs about 2 GB of memory.
 *
 * SQL Server Agent runs in the container, so that change data capture, once a test enabled it with
 * [runSql], captures changes. [runSql] runs `sqlcmd` in the container; a line with `GO` alone ends
 * a batch, as in every `sqlcmd` script.
 */
class SqlServerTlsFixture
private constructor(
    private val authority: TestCertificateAuthority,
    image: String,
    /**
     * A free port of this machine. The container is bound to it explicitly: a port that the
     * container runtime chooses changes when the container restarts.
     */
    override val port: Int,
) : TlsDatabaseFixture {
    override val database: String = "tls_fixture"
    override val username: String = "sa"
    override val password: String = "Pw1-${UUID.randomUUID()}"
    override val trustedCaPem: String = authority.rootCertificatePem
    override val clientIdentity: TestIdentity = authority.client(username)
    override val sessionEncryptedQuery: String =
        "SELECT encrypt_option FROM sys.dm_exec_connections WHERE session_id = @@SPID"

    internal val container: GenericContainer<*> = GenericContainer(DockerImageName.parse(image))

    override val host: String
        get() = container.host

    private var certificate = ServerCertificate.VALID
    private var mode = ServerTls.OFFERED
    private var starts = 0
    private var databaseCreated = false

    /** How many times the server restarted for a change of a setting. */
    internal val restarts: Int
        get() = (starts - 1).coerceAtLeast(0)

    /** How `sqlcmd` in the container reaches the server: over TLS, without verification. */
    private val login: Array<String> = arrayOf("-S", "localhost", "-U", username, "-C")

    private fun startContainer() {
        val identities = ServerIdentities(authority, container.host, KeyAlgorithm.RSA_2048)
        ServerCertificate.entries.forEach {
            val directory = "$DIRECTORY/${ServerIdentities.directory(it)}"
            container.withCopyToContainer(
                Transferable.of(identities[it].chainPem, READABLE_FILE),
                "$directory/server.pem",
            )
            // The server runs as a user of its own and must be able to read the key.
            container.withCopyToContainer(
                Transferable.of(identities[it].keyPem(), READABLE_FILE),
                "$directory/server.key",
            )
        }
        container
            .withCopyToContainer(Transferable.of(trustedCaPem, READABLE_FILE), CA_FILE)
            .withCopyToContainer(Transferable.of(configuration(), READABLE_FILE), CONFIG_FILE)
            .withEnv("ACCEPT_EULA", "Y")
            .withEnv("MSSQL_SA_PASSWORD", password)
            // The capture and cleanup jobs of change data capture are jobs of the agent.
            .withEnv("MSSQL_AGENT_ENABLED", "true")
            .withExposedPorts(SQL_SERVER_PORT)
            .withCreateContainerCmdModifier {
                it.hostConfig!!.withPortBindings(
                    PortBinding(Ports.Binding.bindPort(port), ExposedPort.tcp(SQL_SERVER_PORT)),
                )
            }
        awaitServer()
        // -b: a statement that the server refuses gives an exit code.
        val created = sqlcmd("CREATE DATABASE [$database]", "-b")
        check(created.exitCode == 0) {
            "Cannot create the database: ${created.stdout}${created.stderr}"
        }
        databaseCreated = true
    }

    override fun present(certificate: ServerCertificate) {
        if (certificate == this.certificate) return
        this.certificate = certificate
        restart()
    }

    /** @throws UnsupportedOperationException for [ServerTls.OFF]. */
    override fun tls(mode: ServerTls) {
        if (mode == ServerTls.OFF) {
            throw UnsupportedOperationException("SQL Server cannot run without TLS")
        }
        if (mode == this.mode) return
        this.mode = mode
        restart()
    }

    /** @throws UnsupportedOperationException for `true`. */
    override fun requireClientCertificate(required: Boolean) {
        if (required) {
            throw UnsupportedOperationException("SQL Server has no client certificates")
        }
    }

    override fun runSql(sql: String): String {
        container.copyFileToContainer(
            Transferable.of("SET NOCOUNT ON\nGO\n$sql\nGO\n", READABLE_FILE),
            SCRIPT_FILE,
        )
        val result = exec(SQLCMD, *login, "-d", database, *SCRIPT_OPTIONS, "-i", SCRIPT_FILE)
        check(result.exitCode == 0) {
            "The server refused a statement: ${result.stdout}${result.stderr}".trim()
        }
        return result.stdout.trim()
    }

    /** Stops and removes the container. */
    override fun close() {
        container.stop()
    }

    override fun toString(): String = "SqlServerTlsFixture($certificate, $mode)"

    /** Runs [sql] in the container as [username], over TLS without verification. */
    internal fun sqlcmd(sql: String, vararg options: String): Container.ExecResult =
        exec(SQLCMD, *login, *options, "-Q", sql)

    /** Runs [command] in the container, with the password where `sqlcmd` reads it. */
    private fun exec(vararg command: String): Container.ExecResult =
        container.execInContainer(
            ExecConfig.builder()
                .command(arrayOf(*command))
                .envVars(mapOf("SQLCMDPASSWORD" to password))
                .build(),
        )

    private fun restart() {
        container.copyFileToContainer(Transferable.of(configuration(), READABLE_FILE), CONFIG_FILE)
        // The server process is the container. It is stopped without a wait: what a session
        // committed is on disk, and the server recovers the rest when it starts.
        container.dockerClient.restartContainerCmd(container.containerId).withTimeout(0).exec()
        awaitServer()
    }

    /**
     * Starts the container when it never ran, then waits until the server announced one more
     * start-up in its log, every database is online, and a session can open the database of the
     * fixture: after a restart the server takes connections before it has recovered that database.
     */
    private fun awaitServer() {
        starts++
        val announced =
            Wait.forLogMessage(".*SQL Server is now ready for client connections.*\\s", starts)
                .withStartupTimeout(STARTUP_TIMEOUT)
        if (starts == 1) {
            container.waitingFor(announced).start()
        } else {
            announced.waitUntilReady(container)
        }
        // The database of the fixture exists from the end of the first start.
        val inDatabase = if (databaseCreated) "-d $database" else ""
        val script =
            """
            attempts=0
            until [ "${'$'}($SQLCMD -S localhost -U $username -C $inDatabase -l 5 -h -1 -W -Q '$ALL_ONLINE' 2>/dev/null)" = "0" ]; do
              attempts=${'$'}((attempts + 1))
              [ "${'$'}attempts" -ge $ONLINE_ATTEMPTS ] && exit 2
              sleep 0.2
            done
            """
                .trimIndent()
        val online = exec("sh", "-c", script)
        check(online.exitCode == 0) {
            "The server did not bring its databases online (exit code ${online.exitCode})"
        }
    }

    private fun configuration(): String {
        val directory = "$DIRECTORY/${ServerIdentities.directory(certificate)}"
        return """
            [network]
            tlscert = $directory/server.pem
            tlskey = $directory/server.key
            tlsprotocols = 1.2
            forceencryption = ${if (mode == ServerTls.REQUIRED) 1 else 0}
            """
            .trimIndent() + "\n"
    }

    companion object {
        const val DEFAULT_IMAGE: String = "mcr.microsoft.com/mssql/server:2022-latest"

        /**
         * Starts a server whose certificates [authority] signs.
         *
         * @param image a SQL Server 2022 image for Linux, or a later one that has `sqlcmd` in
         *   `/opt/mssql-tools18/bin`.
         */
        fun start(
            authority: TestCertificateAuthority = TestCertificateAuthority(),
            image: String = DEFAULT_IMAGE,
        ): SqlServerTlsFixture = start(authority, image, HostPorts::free)

        /**
         * [start] with the choice of the host port. The port is free when it is chosen, and another
         * process can take it before the container is bound to it. The container then does not
         * start, and the fixture starts again with the next port ([HostPorts.startOn]).
         */
        internal fun start(
            authority: TestCertificateAuthority,
            image: String,
            freePort: () -> Int,
        ): SqlServerTlsFixture =
            HostPorts.startOn(freePort) { port ->
                val fixture = SqlServerTlsFixture(authority, image, port)
                try {
                    fixture.startContainer()
                    fixture
                } catch (e: RuntimeException) {
                    fixture.close()
                    throw e
                }
            }

        internal const val SQL_SERVER_PORT = 1433
        internal const val DIRECTORY = "/var/opt/mssql/tls-fixture"
        internal const val CA_FILE = "$DIRECTORY/ca.pem"
        internal const val SQLCMD = "/opt/mssql-tools18/bin/sqlcmd"
        private const val SCRIPT_FILE = "/tmp/tls-fixture-run.sql"

        /**
         * A statement that the server refuses ends the script with an exit code (`-b`); quoted
         * identifiers as in a driver session (`-I`); rows without column names and without padding,
         * columns separated by `|`.
         */
        private val SCRIPT_OPTIONS = arrayOf("-b", "-I", "-h", "-1", "-W", "-s", "|")
        private const val CONFIG_FILE = "/var/opt/mssql/mssql.conf"
        private const val ALL_ONLINE =
            "SET NOCOUNT ON; SELECT COUNT(*) FROM sys.databases WHERE state <> 0"
        private const val READABLE_FILE = 0b100_100_100
        private const val ONLINE_ATTEMPTS = 300
        private val STARTUP_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
