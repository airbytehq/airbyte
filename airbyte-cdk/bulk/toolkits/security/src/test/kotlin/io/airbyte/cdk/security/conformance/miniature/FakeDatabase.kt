/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.conformance.TlsContract
import io.airbyte.cdk.security.conformance.TlsModeContract
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.material.ClientIdentity
import io.airbyte.cdk.security.material.KeyStoreFile
import io.airbyte.cdk.security.material.TrustMaterial
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.sql.SQLException

/**
 * A database server that exists in memory only: it keeps the settings that a test gives it, and the
 * [FakeDialect] decides from them how a connection ends. For the tests of the suite that need no
 * container.
 *
 * @param host not a loopback address by default, so that the suite connects to it on Airbyte Cloud
 *   as it is.
 * @param withoutTls false for a server that cannot run without TLS.
 * @param clientCertificates false for a server that has no client certificates.
 */
internal class FakeTlsDatabase(
    private val authority: TestCertificateAuthority,
    override val host: String = "database.conformance.example",
    override val port: Int = 5432,
    private val withoutTls: Boolean = true,
    private val clientCertificates: Boolean = true,
) : TlsDatabaseFixture {
    override val database: String = "fake"
    override val username: String = "fake_user"
    override val password: String = "fake-password-of-the-database-user"
    override val trustedCaPem: String = authority.rootCertificatePem
    override val clientIdentities: List<TestIdentity> =
        KeyAlgorithm.entries.map { authority.client(username, it) }
    override val clientIdentity: TestIdentity = clientIdentities.first()
    override val sessionEncryptedQuery: String = "SESSION ENCRYPTED"

    var certificate: ServerCertificate = ServerCertificate.VALID
        private set

    var tls: ServerTls = ServerTls.OFFERED
        private set

    var clientCertificateRequired: Boolean = false
        private set

    var closed: Boolean = false
        private set

    /** The changes of a setting, in the order in which the server applied them. */
    val changes = mutableListOf<String>()

    override fun present(certificate: ServerCertificate) {
        if (certificate == this.certificate) return
        this.certificate = certificate
        changes += "present($certificate)"
    }

    override fun tls(mode: ServerTls) {
        if (mode == ServerTls.OFF && !withoutTls) {
            throw UnsupportedOperationException("the fake server cannot run without TLS")
        }
        if (mode == tls) return
        tls = mode
        changes += "tls($mode)"
    }

    override fun requireClientCertificate(required: Boolean) {
        if (required && !clientCertificates) {
            throw UnsupportedOperationException("the fake server has no client certificates")
        }
        if (required == clientCertificateRequired) return
        clientCertificateRequired = required
        changes += "requireClientCertificate($required)"
    }

    override fun runSql(sql: String): String = ""

    override fun close() {
        closed = true
    }
}

/**
 * The driver of the [FakeTlsDatabase], for any contract. A mode becomes the properties `encrypt`
 * (`always`, `opportunistic` or `never`), `whenOffered`, `whenRequired`, `verifyChain` and
 * `verifyHost`; the certificate material goes to the driver as the files of the toolkit, and the
 * driver opens them the way a real one does.
 */
internal class FakeDialect(private val contract: TlsContract) : Dialect {
    /** The server that [open] connects to. The harness sets it when it starts the database. */
    lateinit var server: FakeTlsDatabase

    /** The hosts of the connections that were tried. */
    val hosts = mutableListOf<String>()

    override val encryptedModes: List<String> =
        contract.modes.filter { it.encrypts }.map { it.mode }

    override val downgradeParameter: Pair<String, String> = "encrypt" to "never"

    override val createTable: String = ""

    override fun modeProperties(
        settings: MiniatureSettings,
        path: ConnectionPath,
        defects: Set<Defect>,
    ): Map<String, String> {
        val mode: TlsModeContract = contract.modes.single { it.mode == settings.mode }
        val skipsVerification: Boolean =
            when (path) {
                ConnectionPath.MAIN -> Defect.SKIPS_CHAIN_VERIFICATION in defects
                ConnectionPath.CDC -> Defect.CDC_SKIPS_VERIFICATION in defects
            }
        val neverEncrypts: Boolean =
            Defect.CLAIMS_ENCRYPTION in defects && mode.mode == encryptedModes.first()
        return mapOf(
            "encrypt" to
                when {
                    neverEncrypts -> "never"
                    mode.encrypts -> "always"
                    else -> "opportunistic"
                },
            "whenOffered" to mode.encryptsWhenOffered.toString(),
            "whenRequired" to mode.encryptsWhenRequired.toString(),
            "verifyChain" to (mode.verifiesChain && !skipsVerification).toString(),
            "verifyHost" to
                (mode.verifiesHostName &&
                        !skipsVerification &&
                        Defect.SKIPS_HOST_NAME_CHECK !in defects)
                    .toString(),
        )
    }

    override fun trustProperties(trust: TrustMaterial, defects: Set<Defect>): Map<String, String> =
        mapOf("trustFile" to MiniatureConnector.path(trust.toPemFile(), defects))

    override fun identityProperties(
        identity: ClientIdentity,
        defects: Set<Defect>,
    ): Map<String, String> {
        val store: KeyStoreFile = identity.toKeyStoreFile()
        return mapOf(
            "keyStore" to MiniatureConnector.path(store.path, defects),
            "keyStorePassword" to MiniatureConnector.password(store, defects),
        )
    }

    override fun encrypts(properties: Map<String, String>): Boolean =
        properties["encrypt"] == "always"

    override fun statement(operation: String, path: ConnectionPath): String = operation

    override fun open(settings: MiniatureSettings, properties: Map<String, String>): Session {
        hosts += settings.host
        if (settings.password != server.password) throw SQLException("the password is wrong")
        val encrypt: String? = properties["encrypt"]
        val always: Boolean = encrypt == "always"
        val opportunistic: Boolean = encrypt == "opportunistic"
        val encrypted: Boolean =
            when (server.tls) {
                ServerTls.OFF -> if (always) throw SQLException("the server has no TLS") else false
                ServerTls.OFFERED ->
                    always || (opportunistic && properties["whenOffered"] == "true")
                ServerTls.REQUIRED ->
                    if (always || (opportunistic && properties["whenRequired"] == "true")) {
                        true
                    } else {
                        throw SQLException("the server refuses plain connections")
                    }
            }
        if (encrypted) handshake(properties)
        return object : Session {
            override fun first(sql: String): String =
                if (sql == server.sessionEncryptedQuery) encrypted.toString() else "1"

            override fun close() = Unit
        }
    }

    private fun handshake(properties: Map<String, String>) {
        if (properties["verifyChain"] == "true") {
            val trustFile: String =
                properties["trustFile"] ?: throw SQLException("no trusted certificate")
            val trusted: List<String> =
                Files.newInputStream(Path.of(trustFile)).use { input ->
                    CertificateFactory.getInstance("X.509").generateCertificates(input).map {
                        it.toString()
                    }
                }
            val signer: String =
                TrustMaterial.fromPem(server.trustedCaPem, "CA").certificates.single().toString()
            if (server.certificate == ServerCertificate.OTHER_CA || signer !in trusted) {
                throw SQLException("the server certificate is not signed by a trusted authority")
            }
            if (server.certificate == ServerCertificate.EXPIRED) {
                throw SQLException("the server certificate has expired")
            }
        }
        if (
            properties["verifyHost"] == "true" && server.certificate == ServerCertificate.WRONG_HOST
        ) {
            throw SQLException("the server certificate is for another host name")
        }
        if (server.clientCertificateRequired) {
            val storeFile: String =
                properties["keyStore"]
                    ?: throw SQLException("the server requires a client certificate")
            val password: CharArray = properties.getValue("keyStorePassword").toCharArray()
            val store: KeyStore =
                Files.newInputStream(Path.of(storeFile)).use { input ->
                    KeyStore.getInstance("PKCS12").apply { load(input, password) }
                }
            val alias: String = store.aliases().toList().single()
            store.getKey(alias, password) ?: throw SQLException("the key store has no key")
            if (server.clientIdentities.none { it.certificate == store.getCertificate(alias) }) {
                throw SQLException("the server does not accept this client certificate")
            }
        }
    }
}
