/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcUrlParams
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.load.table.DEFAULT_AIRBYTE_INTERNAL_NAMESPACE
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import jakarta.inject.Singleton

data class PostgresConfiguration(
    val host: String,
    val port: Int,
    val database: String,
    val schema: String,
    val username: String,
    val password: String?,
    val ssl: Boolean,
    val sslMode: SslMode?,
    val jdbcProperties: Map<String, String>,
    val cdcDeletionMode: CdcDeletionMode,
    val legacyRawTablesOnly: Boolean,
    val internalTableSchema: String?,
    val dropCascade: Boolean?,
    val unconstrainedNumber: Boolean?,
    val tunnelMethod: SshTunnelMethodConfiguration?,
) : DestinationConfiguration()

/** `jdbc_url_params` names accepted on Airbyte Cloud. */
internal val ALLOWED_JDBC_URL_PARAMS: Set<String> =
    setOf(
        "connectTimeout",
        "loginTimeout",
        "socketTimeout",
        "cancelSignalTimeout",
        "queryTimeout",
        "sslResponseTimeout",
        "tcpKeepAlive",
        "tcpNoDelay",
        "receiveBufferSize",
        "sendBufferSize",
        "maxSendBufferSize",
        "defaultRowFetchSize",
        "adaptiveFetch",
        "adaptiveFetchMaximum",
        "adaptiveFetchMinimum",
        "maxResultBuffer",
        "prepareThreshold",
        "preparedStatementCacheQueries",
        "preparedStatementCacheSizeMiB",
        "databaseMetadataCacheFields",
        "databaseMetadataCacheFieldsMiB",
        "reWriteBatchedInserts",
        "reWriteBatchedInsertsSize",
        "logServerErrorDetail",
        "ApplicationName",
    )

private val HOST_FORBIDDEN_CHARACTERS = setOf('/', '?', '#', '&', ',', '@')

@Singleton
class PostgresConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<PostgresSpecification, PostgresConfiguration> {
    override fun makeWithoutExceptionHandling(pojo: PostgresSpecification): PostgresConfiguration {
        return makeWithOverrides(spec = pojo)
    }

    fun makeWithOverrides(
        spec: PostgresSpecification,
        overrides: Map<String, String> = emptyMap(),
    ): PostgresConfiguration {
        val host = overrides.getOrDefault("host", spec.host)
        if (host.any { it in HOST_FORBIDDEN_CHARACTERS || it.isWhitespace() }) {
            throw ConfigErrorException(
                "Host must be a host name or IP address, without a scheme, path, port or parameters.",
            )
        }
        return PostgresConfiguration(
            host = host,
            port = overrides.getOrDefault("port", spec.port.toString()).toInt(),
            database = overrides.getOrDefault("database", spec.database),
            schema = overrides.getOrDefault("schema", spec.schema),
            username = overrides.getOrDefault("username", spec.username),
            password = overrides.getOrDefault("password", spec.password),
            ssl = spec.ssl ?: true,
            sslMode = spec.sslMode,
            jdbcProperties =
                JdbcUrlParams.parse(
                    overrides.getOrDefault("jdbcUrlParams", spec.jdbcUrlParams),
                    ALLOWED_JDBC_URL_PARAMS,
                    featureFlags,
                    // TODO: change to FAIL on next major release
                    JdbcUrlParams.Enforcement.IGNORE_AND_WARN,
                ),
            cdcDeletionMode = spec.cdcDeletionMode ?: CdcDeletionMode.HARD_DELETE,
            legacyRawTablesOnly = spec.legacyRawTablesOnly ?: false,
            internalTableSchema =
                if (spec.legacyRawTablesOnly == true) {
                    if (spec.internalTableSchema.isNullOrBlank()) {
                        DEFAULT_AIRBYTE_INTERNAL_NAMESPACE
                    } else {
                        spec.internalTableSchema
                    }
                } else {
                    null
                },
            dropCascade = spec.dropCascade ?: false,
            unconstrainedNumber = spec.unconstrainedNumber ?: false,
            tunnelMethod = spec.getTunnelMethodValue(),
        )
    }
}
