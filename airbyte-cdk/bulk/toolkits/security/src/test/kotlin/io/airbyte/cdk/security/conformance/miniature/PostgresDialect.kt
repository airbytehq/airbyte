/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import io.airbyte.cdk.security.material.ClientIdentity
import io.airbyte.cdk.security.material.KeyStoreFile
import io.airbyte.cdk.security.material.TrustMaterial

/** PostgreSQL with the PostgreSQL JDBC driver. A mode is the value of `sslmode`. */
internal object PostgresDialect : Dialect {
    const val TABLE = "conformance_rows"

    override val encryptedModes: List<String> =
        listOf(
            PostgresTlsContract.REQUIRE,
            PostgresTlsContract.VERIFY_CA,
            PostgresTlsContract.VERIFY_FULL,
        )

    override val downgradeParameter: Pair<String, String> = "sslmode" to "disable"

    override val createTable: String =
        "CREATE TABLE IF NOT EXISTS $TABLE (id SERIAL PRIMARY KEY, name TEXT)"

    override fun open(settings: MiniatureSettings, properties: Map<String, String>): Session =
        JdbcSession(
            "jdbc:postgresql://${settings.host}:${settings.port}/${settings.database}",
            properties,
        )

    override fun modeProperties(
        settings: MiniatureSettings,
        path: ConnectionPath,
        defects: Set<Defect>,
    ): Map<String, String> {
        val verifying: Boolean =
            settings.mode in setOf(PostgresTlsContract.VERIFY_CA, PostgresTlsContract.VERIFY_FULL)
        val skipsVerification: Boolean =
            when (path) {
                ConnectionPath.MAIN -> Defect.SKIPS_CHAIN_VERIFICATION in defects
                ConnectionPath.CDC -> Defect.CDC_SKIPS_VERIFICATION in defects
            }
        val sslMode: String =
            when {
                verifying && skipsVerification -> PostgresTlsContract.REQUIRE
                settings.mode == PostgresTlsContract.VERIFY_FULL &&
                    Defect.SKIPS_HOST_NAME_CHECK in defects -> PostgresTlsContract.VERIFY_CA
                settings.mode == PostgresTlsContract.REQUIRE &&
                    Defect.CLAIMS_ENCRYPTION in defects -> PostgresTlsContract.ALLOW
                else -> settings.mode
            }
        val properties =
            mutableMapOf("sslmode" to sslMode, "connectTimeout" to "10", "loginTimeout" to "10")
        if (path == ConnectionPath.CDC) {
            // A logical replication connection, as a change data capture engine opens it.
            properties["replication"] = "database"
            properties["preferQueryMode"] = "simple"
            properties["assumeMinServerVersion"] = "10"
        }
        return properties
    }

    override fun trustProperties(trust: TrustMaterial, defects: Set<Defect>): Map<String, String> =
        mapOf("sslrootcert" to MiniatureConnector.path(trust.toPemFile(), defects))

    /**
     * The driver reads a PKCS12 key store when the file name ends in `.p12` or `.pfx`, takes the
     * entry with the alias `user`, and opens the store and the entry with `sslpassword`.
     */
    override fun identityProperties(
        identity: ClientIdentity,
        defects: Set<Defect>,
    ): Map<String, String> {
        val store: KeyStoreFile = identity.toKeyStoreFile(alias = "user", suffix = ".p12")
        return mapOf(
            "sslkey" to MiniatureConnector.path(store.path, defects),
            "sslpassword" to MiniatureConnector.password(store, defects),
        )
    }

    override fun encrypts(properties: Map<String, String>): Boolean =
        properties["sslmode"] in encryptedModes

    override fun statement(operation: String, path: ConnectionPath): String =
        when (operation) {
            "check" -> "SELECT 1"
            "discover" ->
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = '$TABLE'"
            "read" ->
                when (path) {
                    ConnectionPath.MAIN -> "SELECT COUNT(*) FROM $TABLE"
                    ConnectionPath.CDC -> "IDENTIFY_SYSTEM"
                }
            "write" -> "INSERT INTO $TABLE (name) VALUES ('row')"
            else -> throw IllegalArgumentException("No operation $operation")
        }
}
