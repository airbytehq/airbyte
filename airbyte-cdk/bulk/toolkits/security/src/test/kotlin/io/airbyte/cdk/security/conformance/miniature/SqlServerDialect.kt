/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import io.airbyte.cdk.security.material.ClientIdentity
import io.airbyte.cdk.security.material.KeyStoreFile
import io.airbyte.cdk.security.material.TrustMaterial

/**
 * SQL Server with the Microsoft JDBC driver. A mode is a pair of values of `encrypt` and
 * `trustServerCertificate`.
 */
internal object SqlServerDialect : Dialect {
    const val TABLE = "conformance_rows"

    override val encryptedModes: List<String> =
        listOf(
            SqlServerTlsContract.ENCRYPTED_TRUST_SERVER_CERTIFICATE,
            SqlServerTlsContract.ENCRYPTED_VERIFY_CERTIFICATE,
        )

    override val downgradeParameter: Pair<String, String> = "encrypt" to "false"

    private val LOGIN_ONLY = mapOf("encrypt" to "false", "trustServerCertificate" to "true")

    override val createTable: String =
        "IF OBJECT_ID('$TABLE') IS NULL " +
            "CREATE TABLE $TABLE (id INT IDENTITY PRIMARY KEY, name NVARCHAR(100))"

    override fun open(settings: MiniatureSettings, properties: Map<String, String>): Session =
        JdbcSession(
            "jdbc:sqlserver://${settings.host}:${settings.port};databaseName=${settings.database}",
            properties,
        )

    override fun modeProperties(
        settings: MiniatureSettings,
        path: ConnectionPath,
        defects: Set<Defect>,
    ): Map<String, String> {
        val skipsVerification: Boolean =
            when (path) {
                ConnectionPath.MAIN -> Defect.SKIPS_CHAIN_VERIFICATION in defects
                ConnectionPath.CDC -> Defect.CDC_SKIPS_VERIFICATION in defects
            }
        val encryption: Map<String, String> =
            when (settings.mode) {
                // A server that forces encryption encrypts this session too. The driver then
                // verifies the certificate of that server, unless it is told to trust it.
                SqlServerTlsContract.UNENCRYPTED -> LOGIN_ONLY
                SqlServerTlsContract.ENCRYPTED_TRUST_SERVER_CERTIFICATE ->
                    if (Defect.CLAIMS_ENCRYPTION in defects) {
                        LOGIN_ONLY
                    } else {
                        mapOf("encrypt" to "true", "trustServerCertificate" to "true")
                    }
                SqlServerTlsContract.ENCRYPTED_VERIFY_CERTIFICATE ->
                    mapOf(
                        "encrypt" to "true",
                        "trustServerCertificate" to skipsVerification.toString(),
                    )
                else -> throw IllegalArgumentException("No mode ${settings.mode}")
            }
        return encryption + mapOf("loginTimeout" to "10")
    }

    /** The driver opens the trust store with its path, its type and its password. */
    override fun trustProperties(trust: TrustMaterial, defects: Set<Defect>): Map<String, String> {
        val store: KeyStoreFile = trust.toKeyStoreFile()
        return mapOf(
            "trustStore" to MiniatureConnector.path(store.path, defects),
            "trustStoreType" to store.type,
            "trustStorePassword" to MiniatureConnector.password(store, defects),
        )
    }

    override fun identityProperties(
        identity: ClientIdentity,
        defects: Set<Defect>,
    ): Map<String, String> =
        throw UnsupportedOperationException("SQL Server has no client certificates")

    override fun encrypts(properties: Map<String, String>): Boolean =
        properties["encrypt"]?.lowercase() in setOf("true", "strict")

    override fun statement(operation: String, path: ConnectionPath): String =
        when (operation) {
            "check" -> "SELECT 1"
            "discover" -> "SELECT COUNT(*) FROM sys.tables WHERE name = '$TABLE'"
            "read" ->
                when (path) {
                    ConnectionPath.MAIN -> "SELECT COUNT(*) FROM $TABLE"
                    ConnectionPath.CDC ->
                        "SELECT COUNT(*) FROM sys.databases WHERE is_cdc_enabled = 1"
                }
            "write" -> "INSERT INTO $TABLE (name) VALUES ('row')"
            else -> throw IllegalArgumentException("No operation $operation")
        }
}
