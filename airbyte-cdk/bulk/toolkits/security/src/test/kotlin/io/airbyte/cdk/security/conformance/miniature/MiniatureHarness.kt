/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.CdcConnectionNotIsolated
import io.airbyte.cdk.security.conformance.KnownGap
import io.airbyte.cdk.security.conformance.OperationResult
import io.airbyte.cdk.security.conformance.Side
import io.airbyte.cdk.security.conformance.TlsConformanceHarness
import io.airbyte.cdk.security.conformance.TlsInputs
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.util.Jsons
import java.nio.file.Path

/**
 * The harness of the [MiniatureConnector]: what the test of a real connector writes, for a
 * connector that exists in these tests only.
 *
 * As a source it has the operations check, discover and read and a change data capture path; as a
 * destination it has check and write.
 *
 * @param start starts the fixture of the database.
 * @param shared a fixture that the test class started. The suite then gets a view of it whose
 *   `close()` puts the server back into its first state and leaves it running.
 * @param workingDirectory where a connector with the defect for it leaves its file.
 * @param isolatesCdc false for a harness that cannot open the connection of change data capture
 *   alone, which is what a harness is when it does not say otherwise.
 */
internal class MiniatureHarness(
    private val dialect: Dialect,
    override val side: Side,
    private val start: (TestCertificateAuthority) -> TlsDatabaseFixture,
    defects: Set<Defect> = emptySet(),
    defectOperation: String? = null,
    override val knownGaps: Set<KnownGap> = emptySet(),
    private val shared: TlsDatabaseFixture? = null,
    workingDirectory: Path = Path.of(""),
    private val isolatesCdc: Boolean = true,
) : TlsConformanceHarness {
    private val connector = MiniatureConnector(dialect, defects, defectOperation, workingDirectory)

    override val operations: List<String> =
        when (side) {
            Side.SOURCE -> listOf("check", "discover", "read")
            Side.DESTINATION -> listOf("check", "write")
        }

    override val hasCdc: Boolean = side == Side.SOURCE

    override val downgradeParameter: Pair<String, String> = dialect.downgradeParameter

    override fun startDatabase(authority: TestCertificateAuthority): TlsDatabaseFixture {
        val fixture: TlsDatabaseFixture = shared?.let { KeptRunning(it) } ?: start(authority)
        fixture.runSql(dialect.createTable)
        return fixture
    }

    override fun config(mode: String, fixture: TlsDatabaseFixture, inputs: TlsInputs): String {
        val root: ObjectNode = Jsons.createObjectNode()
        root.put("host", fixture.host)
        root.put("port", fixture.port)
        root.put("database", fixture.database)
        root.put("username", fixture.username)
        root.put("password", fixture.password)
        val sslMode: ObjectNode = root.putObject("ssl_mode").put("mode", mode)
        inputs.caCertificatePem?.let { sslMode.put("ca_certificate", it) }
        inputs.clientCertificatePem?.let { sslMode.put("client_certificate", it) }
        inputs.clientKeyPem?.let { sslMode.put("client_key", it) }
        inputs.clientKeyPassphrase?.let { sslMode.put("client_key_password", it) }
        if (inputs.extraParameters.isNotEmpty()) {
            root.put(
                "jdbc_url_params",
                inputs.extraParameters.entries.joinToString("&") { "${it.key}=${it.value}" },
            )
        }
        if (inputs.sshTunnel) {
            root
                .putObject("tunnel_method")
                .put("tunnel_method", "SSH_PASSWORD_AUTH")
                .put("tunnel_host", "bastion.example.com")
        }
        if (inputs.cdc) root.put("replication_method", "CDC")
        return Jsons.writeValueAsString(root)
    }

    override fun run(operation: String, config: String, cloud: Boolean): OperationResult =
        connector.run(operation, config, cloud)

    override fun query(config: String, sql: String, cloud: Boolean): String =
        connector.query(config, sql, cloud)

    override fun queryCdc(config: String, sql: String, cloud: Boolean): String =
        if (isolatesCdc) {
            connector.query(config, sql, cloud, ConnectionPath.CDC)
        } else {
            throw CdcConnectionNotIsolated()
        }

    override fun secretsIn(config: String): List<String> =
        listOf(Jsons.readTree(config).get("password").asText())

    /** A fixture that outlives the run of the suite that uses it. */
    private class KeptRunning(private val fixture: TlsDatabaseFixture) :
        TlsDatabaseFixture by fixture {
        override fun close() {
            fixture.requireClientCertificate(false)
            fixture.tls(ServerTls.OFFERED)
            fixture.present(ServerCertificate.VALID)
        }
    }
}
