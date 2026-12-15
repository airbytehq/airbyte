/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.snowflake

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcSourceConfiguration
import io.airbyte.cdk.command.JdbcUrlParams
import io.airbyte.cdk.command.SourceConfiguration
import io.airbyte.cdk.command.SourceConfigurationFactory
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** Snowflake-specific implementation of [SourceConfiguration] */
data class SnowflakeSourceConfiguration(
    override val realHost: String,
    override val realPort: Int = 443, // Snowflake uses port 443 for JDBC connections
    // We don't need sshTunnel for Snowflake, but we keep the field for compatibility.
    override val sshTunnel: SshTunnelMethodConfiguration = SshNoTunnelMethod,
    override val sshConnectionOptions: SshConnectionOptions =
        SshConnectionOptions(
            kotlin.time.Duration.ZERO,
            kotlin.time.Duration.ZERO,
            kotlin.time.Duration.ZERO,
        ),
    override val jdbcUrlFmt: String,
    override val connectorJdbcProperties: Map<String, String>,
    override val jdbcUrlParams: String? = null,
    override val featureFlags: Set<FeatureFlag> = emptySet(),
    override val namespaces: Set<String> = emptySet(),
    val schema: String? = null,
    val incremental: IncrementalConfiguration,
    override val maxConcurrency: Int,
    override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(100L),
    override val checkpointTargetInterval: Duration,
    override val checkPrivileges: Boolean,
) : JdbcSourceConfiguration {
    override val global = false
    override val allowedJdbcUrlParams: Set<String> = ALLOWED_JDBC_URL_PARAMS
    override val jdbcUrlParamsEnforcement = JdbcUrlParams.Enforcement.WARN
    override val maxSnapshotReadDuration: Duration? =
        when (incremental) {
            UserDefinedCursorIncrementalConfiguration -> null
        }
}

/**
 * `jdbc_url_params` names accepted on Airbyte Cloud: timeouts, retries, session keep-alive, result
 * fetching and memory, and session labels. Names that change how values are read, what the
 * connector validates, where the driver connects or how it authenticates are not accepted.
 */
internal val ALLOWED_JDBC_URL_PARAMS: Set<String> =
    setOf(
        // Timeouts and retries
        "loginTimeout",
        "networkTimeout",
        "queryTimeout",
        "IMPLICIT_SERVER_SIDE_QUERY_TIMEOUT",
        "HTTP_CLIENT_CONNECTION_TIMEOUT",
        "HTTP_CLIENT_SOCKET_TIMEOUT",
        "maxHttpRetries",
        "retryTimeout",
        "putGetMaxRetries",
        "STATEMENT_TIMEOUT_IN_SECONDS",
        "STATEMENT_QUEUED_TIMEOUT_IN_SECONDS",
        "LOCK_TIMEOUT",
        "HYBRID_TABLE_LOCK_TIMEOUT",
        // Session keep-alive
        "CLIENT_SESSION_KEEP_ALIVE",
        "CLIENT_SESSION_KEEP_ALIVE_HEARTBEAT_FREQUENCY",
        // Result fetching and memory
        "CLIENT_MEMORY_LIMIT",
        "CLIENT_PREFETCH_THREADS",
        "CLIENT_RESULT_CHUNK_SIZE",
        "CLIENT_ENABLE_CONSERVATIVE_MEMORY_USAGE",
        "CLIENT_CONSERVATIVE_MEMORY_ADJUST_STEP",
        "JDBC_EFFICIENT_CHUNK_STORAGE",
        "gzipDisabled",
        "disableQueryContextCache",
        // Session labels
        "QUERY_TAG",
        "application",
        "snowflakeClientInfo",
    )

sealed interface IncrementalConfiguration

data object UserDefinedCursorIncrementalConfiguration : IncrementalConfiguration

@Singleton
class SnowflakeSourceConfigurationFactory
@Inject
constructor(
    val featureFlags: Set<FeatureFlag> = emptySet(),
) :
    SourceConfigurationFactory<
        SnowflakeSourceConfigurationSpecification,
        SnowflakeSourceConfiguration,
    > {

    companion object {
        private val SCHEMES_THE_DRIVER_TOLERATES: List<String> =
            listOf(
                "https://",
                "http://", // # ignore-https-check
            )

        /**
         * Normalizes the `Host` field to what the Snowflake JDBC driver would use anyway: trims
         * whitespace, drops a leading `https://` (or plain `http`) scheme in any case, one trailing
         * `/` and a trailing `:443`, in that order. The result is the bare account domain for the
         * common paste `https://account.snowflakecomputing.com/`. Anything else (a path,
         * credentials, another scheme or port) is kept and left to the Cloud-only syntax check.
         */
        internal fun normalizeHost(raw: String): String {
            var host: String = raw.trim()
            val scheme: String? = SCHEMES_THE_DRIVER_TOLERATES.firstOrNull {
                host.startsWith(it, ignoreCase = true)
            }
            if (scheme != null) {
                host = host.substring(scheme.length)
            }
            return host.removeSuffix("/").removeSuffix(":443")
        }
    }

    override fun makeWithoutExceptionHandling(
        pojo: SnowflakeSourceConfigurationSpecification,
    ): SnowflakeSourceConfiguration {
        // The spec value is left as typed; only the host the connector uses is normalized.
        val realHost: String = normalizeHost(pojo.host)
        val jdbcProperties = mutableMapOf<String, String>()

        // Handle credentials based on auth type
        when (val credentials = pojo.credentials) {
            is UsernamePasswordCredentialsSpecification -> {
                jdbcProperties["user"] = credentials.username
                jdbcProperties["password"] = credentials.password
            }
            is KeyPairCredentialsSpecification -> {
                jdbcProperties["user"] = credentials.username
                jdbcProperties["private_key_file"] = createPrivateKeyFile(credentials.privateKey)
                credentials.privateKeyPassword?.let { jdbcProperties["private_key_file_pwd"] = it }
            }
            is ProgrammaticAccessTokenCredentialsSpecification -> {
                // The Snowflake JDBC driver does not require (or use) a username for the
                // programmatic_access_token authenticator; the token identifies the user.
                jdbcProperties["token"] = credentials.programmaticAccessToken
                jdbcProperties["authenticator"] = "programmatic_access_token"
            }
            else ->
                throw ConfigErrorException(
                    "Unsupported credentials type: ${credentials?.javaClass?.name}",
                )
        }

        jdbcProperties["db"] = pojo.database
        jdbcProperties["warehouse"] = pojo.warehouse

        // Fail at login when the configured warehouse, database or schema does not exist or is not
        // authorized. Without this the session opens anyway and CHECK passes, because SHOW commands
        // and LIMIT 0 probes run without a warehouse; the first real query then fails.
        jdbcProperties["validateDefaultParameters"] = "true"
        // The driver probes the AWS, Azure and GCP instance-metadata endpoints on every new
        // connection (telemetry only; no supported auth method needs it) and waits up to 1 s per
        // probe. The CDK opens a connection per query, so this saves ~2 s each.
        jdbcProperties["disablePlatformDetection"] = "true"
        // The Schema option is an exact name. By default the driver treats `_` and `%` in the
        // schema argument of getTables/getColumns/getPrimaryKeys as LIKE wildcards: it then runs
        // `show ... in database` over every schema and filters client-side (12 minutes for a check
        // on
        // a large account), over-matches other schemas (SCHEMA_A also matched SCHEMAXA) and returns
        // their columns and primary keys as duplicates (airbytehq/airbyte#87000, #86998).
        jdbcProperties["ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS"] = "false"

        pojo.schema?.let { jdbcProperties["schema"] = it }
        pojo.role.let { jdbcProperties["role"] = it }

        // Load Snowflake JDBC driver
        Class.forName("net.snowflake.client.jdbc.SnowflakeDriver")

        val jdbcUrlFmt = "jdbc:snowflake://%s"

        val checkpointTargetInterval: Duration =
            Duration.ofSeconds(pojo.checkpointTargetIntervalSeconds?.toLong() ?: 0)
        if (!checkpointTargetInterval.isPositive) {
            throw ConfigErrorException("Checkpoint Target Interval should be positive")
        }
        val maxConcurrency: Int = pojo.concurrency ?: 0
        if ((pojo.concurrency ?: 0) <= 0) {
            throw ConfigErrorException("Concurrency setting should be positive")
        }
        val incrementalConfiguration: IncrementalConfiguration =
            UserDefinedCursorIncrementalConfiguration
        val configuration =
            SnowflakeSourceConfiguration(
                realHost = realHost,
                jdbcUrlFmt = jdbcUrlFmt,
                connectorJdbcProperties = jdbcProperties,
                jdbcUrlParams = pojo.jdbcUrlParams,
                featureFlags = featureFlags,
                namespaces = setOf(pojo.database),
                schema = pojo.schema,
                incremental = incrementalConfiguration,
                checkpointTargetInterval = checkpointTargetInterval,
                maxConcurrency = maxConcurrency,
                checkPrivileges = pojo.checkPrivileges ?: true,
            )
        // Refuse invalid JDBC URL parameters now rather than at the first connection.
        configuration.jdbcProperties
        return configuration
    }

    /**
     * Writes the private key to an owner-only temporary file (the driver only accepts a file path)
     * and returns its absolute path. The file is removed when the JVM exits.
     */
    private fun createPrivateKeyFile(fileValue: String): String {
        try {
            val path: Path = Files.createTempFile("snowflake-rsa-key", ".p8")
            path.toFile().deleteOnExit()
            Files.writeString(path, fileValue, StandardCharsets.UTF_8)
            return path.toAbsolutePath().toString()
        } catch (e: Exception) {
            throw RuntimeException("Failed to create file for private key", e)
        }
    }
}
