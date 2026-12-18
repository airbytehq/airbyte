/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.security.conformance.ConnectorLogs
import io.airbyte.cdk.security.conformance.OperationResult
import io.airbyte.cdk.security.host.CloudHostCheck
import io.airbyte.cdk.security.material.ClientIdentity
import io.airbyte.cdk.security.material.KeyStoreFile
import io.airbyte.cdk.security.material.TrustMaterial
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import io.airbyte.cdk.security.policy.ConnectionSecurity
import io.airbyte.cdk.util.Jsons
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties

private val log = KotlinLogging.logger {}

/** The settings of the miniature connector, as its configuration JSON has them. */
internal class MiniatureSettings(json: String) {
    private val root: JsonNode = Jsons.readTree(json)
    private val sslMode: JsonNode? = root.get("ssl_mode")

    val host: String = root.get("host").asText()
    val port: Int = root.get("port").asInt()
    val database: String = root.get("database").asText()
    val username: String = root.get("username").asText()
    val password: String = root.get("password").asText()
    val mode: String = sslMode?.get("mode")?.asText() ?: throw ConfigErrorException("No mode")
    val caCertificate: String? = sslMode?.get("ca_certificate")?.asText()
    val clientCertificate: String? = sslMode?.get("client_certificate")?.asText()
    val clientKey: String? = sslMode?.get("client_key")?.asText()
    val clientKeyPassword: String? = sslMode?.get("client_key_password")?.asText()
    val tunnelled: Boolean =
        (root.get("tunnel_method")?.get("tunnel_method")?.asText() ?: NO_TUNNEL) != NO_TUNNEL
    val cdc: Boolean = root.get("replication_method")?.asText() == "CDC"

    /** The free-form parameters of the user: `name=value` pairs separated by `&`. */
    val userParameters: Map<String, String> =
        root
            .get("jdbc_url_params")
            ?.asText()
            .orEmpty()
            .split('&')
            .filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    companion object {
        const val NO_TUNNEL = "NO_TUNNEL"
    }
}

/** The two paths on which the miniature connector builds the properties of a connection. */
internal enum class ConnectionPath {
    /** Check, discover, read and write. */
    MAIN,

    /** The read of change data capture, which has its own property set in a real connector. */
    CDC,
}

/**
 * What the miniature connector knows about one database and its JDBC driver: which driver
 * properties a mode stands for, and how the certificate material of the toolkit reaches the driver.
 */
internal interface Dialect {
    /** The names of the modes that always encrypt. */
    val encryptedModes: List<String>

    /** The user parameter that turns encryption off. */
    val downgradeParameter: Pair<String, String>

    /** Creates the table that the statements of read and write use. */
    val createTable: String

    /** The driver properties of the mode of [settings], with the defects of [defects]. */
    fun modeProperties(
        settings: MiniatureSettings,
        path: ConnectionPath,
        defects: Set<Defect>,
    ): Map<String, String>

    /** The driver properties that hand [trust] to the driver. */
    fun trustProperties(trust: TrustMaterial, defects: Set<Defect>): Map<String, String>

    /** The driver properties that hand [identity] to the driver. */
    fun identityProperties(identity: ClientIdentity, defects: Set<Defect>): Map<String, String>

    /** True when these driver properties cannot give a session that is not encrypted. */
    fun encrypts(properties: Map<String, String>): Boolean

    /** The statement of [operation]; `read` has one for each path. */
    fun statement(operation: String, path: ConnectionPath): String

    /**
     * Opens a session with the driver.
     *
     * @throws SQLException when the server or the driver refuses the connection.
     */
    fun open(settings: MiniatureSettings, properties: Map<String, String>): Session
}

/** An open connection to a database. */
internal interface Session : AutoCloseable {
    /** Runs [sql] and returns the first column of the first row, or the update count. */
    fun first(sql: String): String
}

/** A session of a JDBC driver. */
internal class JdbcSession(url: String, properties: Map<String, String>) : Session {
    private val connection: Connection =
        DriverManager.getConnection(url, Properties().also { it.putAll(properties) })

    override fun first(sql: String): String =
        connection.createStatement().use { statement ->
            if (!statement.execute(sql)) return@use statement.updateCount.toString()
            statement.resultSet.use { rows -> if (rows.next()) rows.getString(1) else "" }
        }

    override fun close() {
        connection.close()
    }
}

/**
 * A connector in miniature: it parses a configuration, builds driver properties with the components
 * of the toolkit, applies the host check and the Cloud rule the way the toolkit documents it, and
 * runs one statement for each operation with the driver of [dialect].
 *
 * @param defects the promises this connector breaks. Empty for the connector that conforms.
 * @param defectOperation the operation of [Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION].
 */
internal class MiniatureConnector(
    private val dialect: Dialect,
    private val defects: Set<Defect> = emptySet(),
    private val defectOperation: String? = null,
    private val workingDirectory: Path = Path.of(""),
) {
    fun run(operation: String, config: String, cloud: Boolean): OperationResult {
        val messages = StringBuilder()
        var failure: Exception? = null
        val logs: String = ConnectorLogs.capture {
            try {
                val settings = MiniatureSettings(config)
                // As a real source does: every operation opens the main connection first, and a
                // read of change data capture then opens the connection of that path.
                val paths: List<ConnectionPath> =
                    if (operation == "read" && settings.cdc) {
                        listOf(ConnectionPath.MAIN, ConnectionPath.CDC)
                    } else {
                        listOf(ConnectionPath.MAIN)
                    }
                log.info { "Executing $operation in mode ${settings.mode}." }
                for (path in paths) {
                    connect(settings, operation, path, cloud).use { session ->
                        val value: String = session.first(dialect.statement(operation, path))
                        messages.append("""{"type":"RESULT","value":"$value"}""").append('\n')
                    }
                }
            } catch (e: Exception) {
                // Without the stack trace, which a real connector logs: the cases that
                // expect a refusal would fill the test log with them.
                log.error { "Failed $operation: $e" }
                failure = e
            }
        }
        val error: Exception? = failure
        return OperationResult(
            succeeded = error == null,
            // Only an error that the connector raised about its configuration. A connection that
            // the server or the driver refuses is not one, also in a check.
            configErrorMessage = (error as? ConfigErrorException)?.message,
            output = messages.toString() + logs,
        )
    }

    /** Runs [sql] on a connection of [path] alone. */
    fun query(
        config: String,
        sql: String,
        cloud: Boolean,
        path: ConnectionPath = ConnectionPath.MAIN,
    ): String = connect(MiniatureSettings(config), "query", path, cloud).use { it.first(sql) }

    /**
     * The configuration factory and the connection factory of a real connector, in one function.
     */
    private fun connect(
        settings: MiniatureSettings,
        operation: String,
        path: ConnectionPath,
        cloud: Boolean,
    ): Session {
        val featureFlags: Set<FeatureFlag> =
            if (cloud) setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT) else emptySet()
        CloudHostCheck.validate(settings.host, settings.tunnelled, featureFlags)

        val properties = LinkedHashMap<String, String>()
        properties["user"] = settings.username
        properties["password"] = settings.password
        properties += dialect.modeProperties(settings, path, defects)
        TrustMaterial.fromPemOrNull(settings.caCertificate, "CA certificate")?.let { trust ->
            properties += dialect.trustProperties(trust, defects)
            if (Defect.LEAVES_FILE_IN_WORKING_DIRECTORY in defects) {
                Files.writeString(
                    workingDirectory.resolve("ca-certificate-${settings.mode}.pem"),
                    settings.caCertificate.orEmpty(),
                )
            }
        }
        val clientCertificate: String? = settings.clientCertificate
        val clientKey: String? = settings.clientKey
        if (!clientCertificate.isNullOrBlank() && !clientKey.isNullOrBlank()) {
            val identity: ClientIdentity =
                ClientIdentity.fromPem(
                    certificatePem = clientCertificate,
                    certificateSetting = "Client certificate",
                    keyPem = clientKey,
                    keySetting = "Client key",
                    keyPassphrase = settings.clientKeyPassword?.toCharArray(),
                    keyPassphraseSetting = "Client key password",
                )
            properties += dialect.identityProperties(identity, defects)
            if (Defect.PRINTS_CLIENT_KEY in defects) log.info { "Client key: $clientKey" }
        }
        val encryptedBeforeUserParameters: Boolean = dialect.encrypts(properties)
        properties += settings.userParameters
        if (Defect.PRINTS_DRIVER_PROPERTIES in defects) {
            log.info { "Driver properties: $properties" }
        } else {
            log.info { "Driver properties: ${properties.keys}" }
        }

        val encrypted: Boolean =
            when {
                Defect.CLAIMS_ENCRYPTION in defects &&
                    settings.mode == dialect.encryptedModes.first() -> true
                Defect.LETS_DOWNGRADE_THROUGH in defects -> encryptedBeforeUserParameters
                else -> dialect.encrypts(properties)
            }
        val exempt: Boolean =
            Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION in defects && operation == defectOperation
        if (!exempt) {
            CloudConnectionPolicy.enforce(
                ConnectionSecurity(
                    encrypted = encrypted,
                    tunnelled = settings.tunnelled,
                    encryptedModes = dialect.encryptedModes,
                ),
                featureFlags,
            )
        }
        // The tunnel of this connector is a marker: the connection goes to the host directly.
        return dialect.open(settings, properties)
    }

    companion object {
        /** For the dialects: the password of [store], which a defect also logs. */
        fun password(store: KeyStoreFile, defects: Set<Defect>): String {
            val password: String = store.password.reveal()
            if (Defect.PRINTS_GENERATED_PASSWORD in defects) {
                log.info { "Key store password: $password" }
            }
            return password
        }

        /** For the dialects: the path of a private file, which a defect opens to everyone. */
        fun path(file: Path, defects: Set<Defect>): String {
            if (Defect.WIDENS_FILE_PERMISSIONS in defects) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))
            }
            return file.toString()
        }
    }
}
