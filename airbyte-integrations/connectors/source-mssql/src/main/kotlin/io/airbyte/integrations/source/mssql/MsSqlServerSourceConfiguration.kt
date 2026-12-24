/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.*
import io.airbyte.cdk.jdbc.SSLCertificateUtils
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.sockets.DATA_CHANNEL_PROPERTY_PREFIX
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import org.apache.commons.lang3.RandomStringUtils

private val log = KotlinLogging.logger {}

class MsSqlServerSourceConfiguration(
    override val realHost: String,
    override val realPort: Int,
    override val sshTunnel: SshTunnelMethodConfiguration?,
    override val sshConnectionOptions: SshConnectionOptions,
    override val jdbcUrlFmt: String,
    override val connectorJdbcProperties: Map<String, String>,
    override val jdbcUrlParams: String?,
    override val featureFlags: Set<FeatureFlag>,
    override val namespaces: Set<String>,
    override val maxConcurrency: Int,
    override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(100L),
    override val checkpointTargetInterval: Duration,
    override val checkPrivileges: Boolean,
    override val debeziumHeartbeatInterval: Duration = Duration.ofSeconds(10),
    val incrementalReplicationConfiguration: IncrementalConfiguration,
    val databaseName: String,
    val authentication: MsSqlServerAuthentication,
) : JdbcSourceConfiguration, CdcSourceConfiguration {
    override val allowedJdbcUrlParams: Set<String> = ALLOWED_JDBC_URL_PARAMS
    // TODO: change to FAIL on next major release
    override val jdbcUrlParamsEnforcement = JdbcUrlParams.Enforcement.IGNORE_AND_WARN

    override val global = incrementalReplicationConfiguration is CdcIncrementalConfiguration
    override val maxSnapshotReadDuration: Duration? =
        (incrementalReplicationConfiguration as? CdcIncrementalConfiguration)?.initialLoadTimeout

    /** Required to inject [MsSqlServerSourceConfiguration] directly. */
    @Factory
    private class MicronautFactory {
        @Singleton
        fun mssqlServerSourceConfig(
            factory:
                SourceConfigurationFactory<
                    MsSqlServerSourceConfigurationSpecification,
                    MsSqlServerSourceConfiguration,
                >,
            supplier:
                ConfigurationSpecificationSupplier<MsSqlServerSourceConfigurationSpecification>,
        ): MsSqlServerSourceConfiguration = factory.make(supplier.get())
    }
}

/** `jdbc_url_params` names accepted on Airbyte Cloud. */
internal val ALLOWED_JDBC_URL_PARAMS: Set<String> =
    setOf(
        // Timeouts.
        "loginTimeout",
        "queryTimeout",
        "socketTimeout",
        "lockTimeout",
        // Network.
        "packetSize",
        // Labels.
        "applicationName",
    )

sealed interface IncrementalConfiguration

/**
 * Resolved authentication configuration for the MSSQL source. See
 * [MsSqlServerSourceConfigurationSpecification] for the spec-layer counterparts.
 */
sealed interface MsSqlServerAuthentication

data class SqlPasswordAuthentication(
    val username: String,
    val password: String,
) : MsSqlServerAuthentication

data class ActiveDirectoryServicePrincipalAuthentication(
    val tenantId: String?,
    val clientId: String,
    val clientSecret: String,
) : MsSqlServerAuthentication

/**
 * Translates a resolved authentication mode into the driver properties the Microsoft JDBC driver
 * expects. These keys are intentionally the exact names mssql-jdbc consumes so the map can be
 * forwarded as-is to [JdbcConnectionFactory] via [MsSqlServerSourceConfiguration.jdbcProperties].
 *
 * For Debezium wiring, see [toDebeziumDatabaseProperties] and [toDebeziumDriverProperties], which
 * split this same set of keys across Debezium's `database.*` (auth identity) and `driver.*` (JDBC
 * pass-through) prefixes as required by Debezium 3.5+.
 */
fun MsSqlServerAuthentication.toJdbcProperties(): Map<String, String> =
    when (this) {
        is SqlPasswordAuthentication ->
            mapOf(
                "user" to username,
                "password" to password,
                "authentication" to "SqlPassword",
            )
        is ActiveDirectoryServicePrincipalAuthentication ->
            // TODO: multi-tenant service principals require mssql-jdbc 13.x or newer; the pinned
            // driver (12.10) ignores tenantId. We still emit the standard user/password/auth keys
            // here and log informationally in the factory when tenantId is set.
            mapOf(
                "user" to clientId,
                "password" to clientSecret,
                "authentication" to "ActiveDirectoryServicePrincipal",
            )
    }

/**
 * Auth identity keys that Debezium expects under its `database.*` namespace. Everything else (the
 * `authentication` mode and any other mssql-jdbc connection property) is forwarded through
 * Debezium's `driver.*` pass-through instead.
 */
private val DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS: Set<String> = setOf("user", "password")

/**
 * Properties that should be forwarded to Debezium under the `database.*` prefix. For Entra ID
 * service principal, this is `user`=`clientId` and `password`=`clientSecret`; the driver-level
 * `authentication` mode is separate — see [toDebeziumDriverProperties].
 *
 * Per the Debezium 3.5 SQL Server docs: `database.user`/`database.password` are the auth identity;
 * `database.password` is optional when using Microsoft Entra managed identity authentication.
 */
fun MsSqlServerAuthentication.toDebeziumDatabaseProperties(): Map<String, String> =
    toJdbcProperties().filterKeys { it in DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS }

/**
 * Properties that should be forwarded to Debezium under the `driver.*` prefix, which Debezium
 * strips and passes through to the Microsoft JDBC Driver for SQL Server as connection properties.
 *
 * The key property here is `driver.authentication` — introduced in Debezium 3.5 for Microsoft Entra
 * authentication — which maps to the mssql-jdbc `authentication` connection property
 * (`SqlPassword`, `ActiveDirectoryServicePrincipal`, `ActiveDirectoryManagedIdentity`, etc.).
 *
 * See:
 * https://debezium.io/documentation/reference/3.5/connectors/sqlserver.html#sqlserver-property-driver-authentication
 */
fun MsSqlServerAuthentication.toDebeziumDriverProperties(): Map<String, String> =
    toJdbcProperties().filterKeys { it !in DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS }

data class UserDefinedCursorIncrementalConfiguration(val excludeTodaysData: Boolean = false) :
    IncrementalConfiguration

data class CdcIncrementalConfiguration(
    val initialWaitingSeconds: Duration,
    val invalidCdcCursorPositionBehavior: InvalidCdcCursorPositionBehavior,
    val initialLoadTimeout: Duration,
    val pollIntervalMs: Int,
    val maxIterationTransactions: Int,
) : IncrementalConfiguration

enum class InvalidCdcCursorPositionBehavior {
    FAIL_SYNC,
    RESET_SYNC,
}

data class ChangeTrackingIncrementalConfiguration(
    val invalidChangeVersionBehavior: InvalidChangeVersionBehavior,
) : IncrementalConfiguration

enum class InvalidChangeVersionBehavior {
    FAIL_SYNC,
    RESET_SYNC,
}

@Singleton
class MsSqlServerSourceConfigurationFactory
@Inject
constructor(
    val featureFlags: Set<FeatureFlag>,
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.medium}")
    val dataChannelMedium: String = DataChannelMedium.STDIO.name,
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.socket-paths}")
    val socketPaths: List<String> = emptyList(),
) :
    SourceConfigurationFactory<
        MsSqlServerSourceConfigurationSpecification,
        MsSqlServerSourceConfiguration,
    > {

    constructor() : this(emptySet(), DataChannelMedium.STDIO.name, emptyList())

    override fun makeWithoutExceptionHandling(
        pojo: MsSqlServerSourceConfigurationSpecification,
    ): MsSqlServerSourceConfiguration {
        val endpoint = MssqlConnectionValidation.endpoint(pojo.host)
        val host = endpoint.host
        MssqlConnectionValidation.database(pojo.database)
        val userJdbcProperties = mutableMapOf<String, String>()

        // Parse URL parameters from jdbcUrlParams
        val pattern = "^([^=]+)=(.*)$".toRegex()
        for (pair in (pojo.jdbcUrlParams ?: "").trim().split("&".toRegex())) {
            if (pair.isBlank()) {
                continue
            }
            val result: MatchResult? = pattern.matchEntire(pair)
            if (result == null) {
                log.warn { "Ignoring invalid JDBC URL parameter." }
            } else {
                val key = MssqlConnectionValidation.parameterName(result.groupValues[1])
                if (key == null) {
                    // The driver ignores names it does not define. Debezium reads the same map, so
                    // they are dropped here instead of forwarded.
                    val name =
                        MssqlConnectionValidation.describeIgnoredParameter(result.groupValues[1])
                    log.warn {
                        "Ignoring JDBC URL parameter $name: " +
                            "it is not a Microsoft JDBC driver property."
                    }
                    continue
                }
                val urlEncodedValue: String = result.groupValues[2].trim()
                val value = URLDecoder.decode(urlEncodedValue, StandardCharsets.UTF_8)
                // Matching connection settings must retain the tunnel and configured database.
                when (key) {
                    "serverName" -> MssqlConnectionValidation.serverName(value, host)
                    "portNumber" -> MssqlConnectionValidation.portNumber(value, pojo.port)
                    "databaseName" -> MssqlConnectionValidation.databaseName(value, pojo.database)
                    "keyStoreAuthentication" ->
                        userJdbcProperties[key] =
                            MssqlConnectionValidation.keyStoreAuthentication(value)
                    else -> userJdbcProperties[key] = value
                }
            }
        }

        val incrementalSpec = pojo.getIncrementalValue()
        val incrementalReplicationConfiguration =
            when (incrementalSpec) {
                is UserDefinedCursor -> {
                    UserDefinedCursorIncrementalConfiguration(
                        excludeTodaysData = incrementalSpec.excludeTodaysData ?: false,
                    )
                }
                is Cdc -> {
                    val initialWaitingSeconds: Duration =
                        Duration.ofSeconds(incrementalSpec.initialWaitingSeconds?.toLong() ?: 300L)
                    val initialLoadTimeout: Duration =
                        Duration.ofHours(incrementalSpec.initialLoadTimeoutHours?.toLong() ?: 8L)
                    val invalidCdcCursorPositionBehavior: InvalidCdcCursorPositionBehavior =
                        if (incrementalSpec.invalidCdcCursorPositionBehavior == "Fail sync") {
                            InvalidCdcCursorPositionBehavior.FAIL_SYNC
                        } else {
                            InvalidCdcCursorPositionBehavior.RESET_SYNC
                        }

                    // Validate poll interval vs heartbeat interval
                    val pollIntervalMs =
                        incrementalSpec.pollIntervalMs
                            ?: MsSqlServerSourceConfigurationSpecification.DEFAULT_POLL_INTERVAL_MS
                    val heartbeatIntervalMs =
                        MsSqlServerSourceConfigurationSpecification.DEFAULT_HEARTBEAT_INTERVAL_MS
                    if (pollIntervalMs >= heartbeatIntervalMs) {
                        throw ConfigErrorException(
                            "Poll interval ($pollIntervalMs ms) must be smaller than heartbeat interval ($heartbeatIntervalMs ms). " +
                                "Please reduce the poll interval to a value less than $heartbeatIntervalMs ms.",
                        )
                    }

                    val maxIterationTransactions =
                        incrementalSpec.maxIterationTransactions
                            ?: MsSqlServerSourceConfigurationSpecification
                                .DEFAULT_MAX_ITERATION_TRANSACTIONS
                    if (maxIterationTransactions < 0) {
                        throw ConfigErrorException(
                            "Max transactions per CDC iteration ($maxIterationTransactions) must be 0 (unbounded) or a positive number.",
                        )
                    }

                    CdcIncrementalConfiguration(
                        initialWaitingSeconds,
                        invalidCdcCursorPositionBehavior,
                        initialLoadTimeout,
                        pollIntervalMs,
                        maxIterationTransactions,
                    )
                }
                is ChangeTracking ->
                    ChangeTrackingIncrementalConfiguration(
                        if (incrementalSpec.invalidChangeVersionBehavior == "Re-sync data") {
                            InvalidChangeVersionBehavior.RESET_SYNC
                        } else {
                            InvalidChangeVersionBehavior.FAIL_SYNC
                        },
                    )
            }

        val sshTunnel: SshTunnelMethodConfiguration? = pojo.getTunnelMethodValue()

        // Resolve the authentication mode. If the Entra ID fields are filled, use service
        // principal auth; otherwise fall back to the top-level username/password fields.
        val resolvedAuth: MsSqlServerAuthentication =
            if (!pojo.clientId.isNullOrBlank() && !pojo.clientSecret.isNullOrBlank()) {
                if (!pojo.tenantId.isNullOrBlank()) {
                    log.info {
                        "tenant_id is informational only at the currently pinned " +
                            "mssql-jdbc version (12.10); multi-tenant service " +
                            "principals require driver 13.x or newer."
                    }
                }
                ActiveDirectoryServicePrincipalAuthentication(
                    tenantId = pojo.tenantId,
                    clientId = pojo.clientId!!,
                    clientSecret = pojo.clientSecret!!,
                )
            } else {
                val username = pojo.username
                val password = pojo.password
                if (username.isNullOrBlank() || password.isNullOrBlank()) {
                    throw ConfigErrorException(
                        "Authentication is not configured: provide username/password " +
                            "or configure Entra ID authentication.",
                    )
                }
                SqlPasswordAuthentication(username, password)
            }

        // Hard error: Microsoft Entra ID authentication requires an encrypted connection.
        val isEntraIdAuth = resolvedAuth !is SqlPasswordAuthentication
        if (
            isEntraIdAuth &&
                pojo.getEncryptionValue() is MsSqlServerEncryptionDisabledConfigurationSpecification
        ) {
            throw ConfigErrorException(
                "Microsoft Entra ID authentication requires an encrypted connection. " +
                    "Please set ssl_mode to 'encrypted_verify_certificate' or " +
                    "'encrypted_trust_server_certificate'.",
            )
        }

        // Check if encryption was explicitly set in JSON (encryptionJson != null)
        // vs using the default value (encryptionJson == null).
        // Old connector used "ssl_method" field which was optional, so legacy configs
        // won't have ssl_mode at all, resulting in encryptionJson being null.
        val isLegacyConfig = pojo.encryptionJson == null
        val jdbcEncryption =
            when (val encryptionSpec: EncryptionSpecification? = pojo.getEncryptionValue()) {
                is MsSqlServerEncryptionDisabledConfigurationSpecification -> {
                    // For legacy configs without ssl_mode field, allow unencrypted for backward
                    // compatibility
                    // even in cloud deployments. This handles migration from old connector
                    // versions.
                    if (isLegacyConfig) {
                        log.warn {
                            "No encryption configuration found in JSON. " +
                                "This appears to be a legacy configuration migrated from an older connector version. " +
                                "Consider adding SSL encryption for better security."
                        }
                        mapOf("encrypt" to "false", "trustServerCertificate" to "true")
                    } else {
                        // Explicitly disabled encryption (user set ssl_mode.mode = "unencrypted")
                        // should fail in cloud without SSH tunnel
                        if (
                            featureFlags.contains(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT) &&
                                sshTunnel is SshNoTunnelMethod
                        ) {
                            throw ConfigErrorException(
                                "Connection from Airbyte Cloud requires " +
                                    "SSL encryption or an SSH tunnel.",
                            )
                        } else {
                            mapOf("encrypt" to "false", "trustServerCertificate" to "true")
                        }
                    }
                }
                null -> {
                    // This should never happen since getEncryptionValue() has a default
                    mapOf("encrypt" to "false", "trustServerCertificate" to "true")
                }
                is MsSqlServerEncryptionRequiredTrustServerCertificateConfigurationSpecification ->
                    mapOf("encrypt" to "true", "trustServerCertificate" to "true")
                is SslVerifyCertificate -> {
                    val certificate = encryptionSpec.certificate
                    val trustStoreProperties =
                        if (certificate == null) {
                            emptyMap()
                        } else {
                            val password = RandomStringUtils.secure().next(100)
                            val keyStoreUri =
                                SSLCertificateUtils.keyStoreFromCertificate(certificate, password)
                            mapOf(
                                "trustStore" to keyStoreUri.path,
                                "trustStorePassword" to password,
                            )
                        }
                    val hostNameInCertificate = encryptionSpec.hostNameInCertificate
                    val hostNameProperties =
                        if (hostNameInCertificate == null) {
                            emptyMap()
                        } else {
                            mapOf("hostNameInCertificate" to hostNameInCertificate)
                        }
                    trustStoreProperties +
                        hostNameProperties +
                        mapOf("encrypt" to "true", "trustServerCertificate" to "false")
                }
            }

        val connectorJdbcProperties: Map<String, String> =
            resolvedAuth.toJdbcProperties() + jdbcEncryption + ("databaseName" to pojo.database)
        // The CDK lets a user pair replace a connector property, so the ones that must not are left
        // out here. `host\instance` in Host is only a default for the driver's own property.
        val jdbcUrlParams: String =
            (userJdbcProperties - connectorJdbcProperties.keys)
                .map { (name, value) ->
                    "$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
                }
                .joinToString("&")
        val instanceProperties: Map<String, String> =
            endpoint.instanceName?.let { mapOf("instanceName" to it) } ?: emptyMap()

        // Validate and process configuration values
        val checkpointTargetInterval: Duration =
            Duration.ofSeconds(pojo.checkpointTargetIntervalSeconds?.toLong() ?: 300L)
        if (!checkpointTargetInterval.isPositive) {
            throw ConfigErrorException("Checkpoint Target Interval should be positive")
        }

        var maxConcurrency: Int? = pojo.concurrency

        log.info { "maxConcurrency: $maxConcurrency. socket paths: ${socketPaths.size}" }

        // If maxConcurrency is set, we use it.
        // Otherwise, we use the number of socket paths provided for speed mode
        // Or 1 for legacy mode
        maxConcurrency =
            when (DataChannelMedium.valueOf(dataChannelMedium)) {
                DataChannelMedium.STDIO -> maxConcurrency ?: 1
                DataChannelMedium.SOCKET -> maxConcurrency ?: socketPaths.size
            }
        log.info { "Effective concurrency: $maxConcurrency" }

        if (maxConcurrency <= 0) {
            throw ConfigErrorException("Concurrency setting should be positive")
        }

        return MsSqlServerSourceConfiguration(
            realHost = host,
            realPort = pojo.port,
            sshTunnel = sshTunnel,
            sshConnectionOptions = SshConnectionOptions.fromAdditionalProperties(emptyMap()),
            checkpointTargetInterval = checkpointTargetInterval,
            jdbcUrlFmt = "jdbc:sqlserver://;serverName=%s;portNumber=%d",
            namespaces = pojo.schemas?.takeIf { it.isNotEmpty() }?.toSet() ?: emptySet(),
            connectorJdbcProperties = connectorJdbcProperties + instanceProperties,
            jdbcUrlParams = jdbcUrlParams,
            featureFlags = featureFlags,
            maxConcurrency = maxConcurrency,
            checkPrivileges = pojo.checkPrivileges ?: true,
            debeziumHeartbeatInterval =
                Duration.ofMillis(
                    MsSqlServerSourceConfigurationSpecification.DEFAULT_HEARTBEAT_INTERVAL_MS,
                ),
            incrementalReplicationConfiguration = incrementalReplicationConfiguration,
            databaseName = pojo.database,
            authentication = resolvedAuth,
        )
    }
}
