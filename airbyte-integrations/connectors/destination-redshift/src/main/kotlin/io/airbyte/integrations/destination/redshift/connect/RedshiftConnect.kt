/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.connect

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcUrlParams
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.startTunnelAndGetEndpoint
import io.airbyte.integrations.destination.redshift.config.RedshiftConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import java.util.Locale
import kotlin.time.Duration.Companion.minutes

private val log = KotlinLogging.logger {}

/**
 * Manages Redshift JDBC connections with support for:
 * - HikariCP connection pooling
 * - SSL encryption (always enabled)
 * - SSH tunnel resolution (key-auth and password-auth)
 * - Configurable JDBC URL parameters
 */
@Singleton
class RedshiftConnect(
    private val configuration: RedshiftConfiguration,
    private val featureFlags: Set<FeatureFlag>,
) {

    /**
     * Resolves the database endpoint, tunneling through SSH if configured. When an SSH tunnel is
     * configured, this opens a local port-forward and returns the tunnel's local address.
     * Otherwise, the direct host/port is used.
     */
    fun resolveEndpoint(): String {
        val ssh = configuration.tunnelMethod ?: SshNoTunnelMethod
        return startTunnelAndGetEndpoint(ssh, configuration.host, configuration.port)
    }

    /** Creates a fully configured [HikariDataSource] for Redshift */
    fun createDataSource(): HikariDataSource {
        val connectionProperties = buildConnectionProperties()
        val endpoint = resolveEndpoint()
        val jdbcUrl = "jdbc:redshift://$endpoint/${configuration.database}"

        log.info { "Creating Redshift DataSource for $endpoint/${configuration.database}" }

        val hikariConfig =
            HikariConfig().apply {
                connectionTimeout = 2.minutes.inWholeMilliseconds
                minimumIdle = 0
                initializationFailTimeout = -1
                this.jdbcUrl = jdbcUrl
                username = configuration.username
                password = configuration.password
                schema = configuration.schema

                connectionProperties.forEach { (key, value) -> addDataSourceProperty(key, value) }
            }

        return HikariDataSource(hikariConfig)
    }

    /**
     * Merges the default SSL connection properties with the parsed `jdbc_url_params`. The driver
     * reads property names without regard to case, so a user property replaces a default of the
     * same name in any capitalization.
     */
    internal fun buildConnectionProperties(): Map<String, String> {
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags) {
            if (listOf(configuration.host, configuration.database).any { '?' in it || ';' in it }) {
                throw ConfigErrorException(
                    "Enter only a Redshift hostname and database name. Put supported options in JDBC URL Parameters.",
                )
            }
            // Checked before the allow list, so that these names are refused instead of ignored.
            // Only names are read here; values are decoded by the parse below.
            val names =
                configuration.jdbcUrlParams.orEmpty().trim().removePrefix("?").split("&").map {
                    it.substringBefore("=").trim()
                }
            if (names.any { it.lowercase(Locale.ROOT) in AUTHENTICATION_PROPERTIES }) {
                throw ConfigErrorException(
                    "Redshift JDBC authentication parameters are not supported on Airbyte Cloud. Remove them and use the configured database username and password.",
                )
            }
        }
        val userParams =
            JdbcUrlParams.parse(
                configuration.jdbcUrlParams,
                ALLOWED_JDBC_URL_PARAMS,
                featureFlags,
                // TODO: change to FAIL on next major release
                JdbcUrlParams.Enforcement.IGNORE_AND_WARN,
            )
        val userParamNames = userParams.keys.map { it.lowercase(Locale.ROOT) }.toSet()

        val properties =
            mutableMapOf(
                "ssl" to "true",
                "sslfactory" to SSL_FACTORY,
            )
        // sslmode and sslfactory are mutually exclusive in the Redshift JDBC driver.
        if ("sslmode" in userParamNames) {
            properties.remove("sslfactory")
        }
        properties.keys.removeAll { it in userParamNames }
        properties.putAll(userParams)
        return properties
    }

    companion object {
        const val SSL_FACTORY = "com.amazon.redshift.ssl.NonValidatingFactory"

        private val AUTHENTICATION_PROPERTIES =
            setOf(
                "iam",
                "iamauth",
                "plugin_name",
                "credentials_provider",
                "profile",
                "accesskeyid",
                "secretaccesskey",
                "sessiontoken",
                "authprofile",
                "idp_host",
                "idp_port",
                "idp_tenant",
                "idp_response_timeout",
                "preferred_role",
                "login_url",
                "logintorp",
                "partner_spid",
                "rolearn",
                "rolesessionname",
                "inifile",
                "inisection",
                "webidentitytoken",
                "providername",
                "endpointurl",
                "stsendpointurl",
                "token_type",
                "identity_namespace",
                "idc_client_display_name",
            )
    }
}

/**
 * `jdbc_url_params` names accepted on Airbyte Cloud. The Redshift driver reads names without regard
 * to case; they are written here as the driver documents them.
 */
internal val ALLOWED_JDBC_URL_PARAMS: Set<String> =
    setOf(
        // Timeouts and keep-alive.
        "connectTimeout",
        "loginTimeout",
        "socketTimeout",
        "cancelSignalTimeout",
        "tcpKeepAlive",
        // Network.
        "receiveBufferSize",
        "sendBufferSize",
        "compression",
        // Statements and caching.
        "prepareThreshold",
        "preparedStatementCacheQueries",
        "preparedStatementCacheSizeMiB",
        "databaseMetadataCacheFields",
        "databaseMetadataCacheFieldsMiB",
        "defaultRowFetchSize",
        "maxResultBuffer",
        "reWriteBatchedInserts",
        "reWriteBatchedInsertsSize",
        // Labels and logging.
        "ApplicationName",
        "queryGroup",
        "logServerErrorDetail",
        // SSL. sslmode=verify-ca and verify-full turn on certificate verification.
        // TODO: in the next major version, replace these with an explicit SSL mode config field,
        // like the other connectors, and remove them from this list.
        "ssl",
        "sslmode",
    )
