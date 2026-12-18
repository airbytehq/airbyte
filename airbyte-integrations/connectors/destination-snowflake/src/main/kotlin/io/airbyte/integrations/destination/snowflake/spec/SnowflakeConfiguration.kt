/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcUrlParams
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.DestinationConfigurationFactory
import io.airbyte.cdk.load.table.DEFAULT_AIRBYTE_INTERNAL_NAMESPACE
import jakarta.inject.Singleton

data class SnowflakeConfiguration(
    val host: String,
    val role: String,
    val warehouse: String,
    val database: String,
    val schema: String,
    val username: String,
    val authType: AuthTypeConfiguration,
    val cdcDeletionMode: CdcDeletionMode,
    val legacyRawTablesOnly: Boolean,
    val internalTableSchema: String,
    val trimSpace: Boolean,
    val jdbcProperties: Map<String, String>,
    val retentionPeriodDays: Int,
    val numberDataTypeConversion: NumberDataType = NumberDataType.FLOAT,
) : DestinationConfiguration()

sealed interface AuthTypeConfiguration

data class KeyPairAuthConfiguration(
    val privateKey: String,
    val privateKeyPassword: String?,
) : AuthTypeConfiguration

data class UsernamePasswordAuthConfiguration(
    val password: String,
) : AuthTypeConfiguration

data class ProgrammaticAccessTokenAuthConfiguration(
    val programmaticAccessToken: String,
) : AuthTypeConfiguration

/**
 * `jdbc_url_params` names accepted on Airbyte Cloud. Names match without regard to case. The
 * connector's own settings, such as `networkTimeout` and `application`, take precedence over these.
 */
internal val ALLOWED_JDBC_URL_PARAMS: Set<String> =
    setOf(
        "loginTimeout",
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
        "CLIENT_SESSION_KEEP_ALIVE",
        "CLIENT_SESSION_KEEP_ALIVE_HEARTBEAT_FREQUENCY",
        "CLIENT_MEMORY_LIMIT",
        "CLIENT_PREFETCH_THREADS",
        "CLIENT_RESULT_CHUNK_SIZE",
        "CLIENT_ENABLE_CONSERVATIVE_MEMORY_USAGE",
        "CLIENT_CONSERVATIVE_MEMORY_ADJUST_STEP",
        "JDBC_EFFICIENT_CHUNK_STORAGE",
        "gzipDisabled",
        "disableQueryContextCache",
        "QUERY_TAG",
        "snowflakeClientInfo",
    )

/**
 * The host becomes part of the JDBC URL, where the driver reads anything after `?` as connection
 * parameters. A scheme and a trailing `/` are accepted, because the driver accepts them.
 */
private fun validatedHost(host: String): String {
    if (host.any { it == '?' || it == '#' || it == '&' }) {
        throw ConfigErrorException("Host must be the account's host name, without parameters.")
    }
    return host
}

@Singleton
class SnowflakeConfigurationFactory(private val featureFlags: Set<FeatureFlag>) :
    DestinationConfigurationFactory<SnowflakeSpecification, SnowflakeConfiguration> {
    override fun makeWithoutExceptionHandling(
        pojo: SnowflakeSpecification,
    ): SnowflakeConfiguration {
        val authTypeConfig =
            when (pojo.credentials) {
                is KeyPairAuthSpecification -> {
                    // Despite what Kotlin thinks, this cast is necessary
                    @Suppress("USELESS_CAST")
                    val keyPairAuthSpec = pojo.credentials as KeyPairAuthSpecification
                    KeyPairAuthConfiguration(
                        keyPairAuthSpec.privateKey,
                        keyPairAuthSpec.privateKeyPassword,
                    )
                }
                is UsernamePasswordAuthSpecification -> {
                    // Despite what Kotlin thinks, this cast is necessary
                    @Suppress("USELESS_CAST")
                    val usernamePasswordAuthSpec =
                        pojo.credentials as UsernamePasswordAuthSpecification
                    UsernamePasswordAuthConfiguration(usernamePasswordAuthSpec.password)
                }
                is ProgrammaticAccessTokenAuthSpecification -> {
                    // Despite what Kotlin thinks, this cast is necessary
                    @Suppress("USELESS_CAST")
                    val patAuthSpec = pojo.credentials as ProgrammaticAccessTokenAuthSpecification
                    ProgrammaticAccessTokenAuthConfiguration(patAuthSpec.programmaticAccessToken)
                }
                null -> {
                    UsernamePasswordAuthConfiguration("")
                }
            }

        return SnowflakeConfiguration(
            host = validatedHost(pojo.host),
            role = pojo.role,
            warehouse = pojo.warehouse,
            database = pojo.database,
            schema = pojo.schema,
            username = pojo.username,
            authType = authTypeConfig,
            cdcDeletionMode = pojo.cdcDeletionMode ?: CdcDeletionMode.HARD_DELETE,
            legacyRawTablesOnly = pojo.legacyRawTablesOnly ?: false,
            internalTableSchema =
                pojo.internalTableSchema?.takeUnless(String::isBlank)
                    ?: DEFAULT_AIRBYTE_INTERNAL_NAMESPACE,
            trimSpace = pojo.trimSpace ?: true,
            jdbcProperties =
                JdbcUrlParams.parse(
                    pojo.jdbcUrlParams,
                    ALLOWED_JDBC_URL_PARAMS,
                    featureFlags,
                    // TODO: change to FAIL on next major release
                    JdbcUrlParams.Enforcement.IGNORE_AND_WARN,
                ),
            retentionPeriodDays = pojo.retentionPeriodDays ?: 1,
            numberDataTypeConversion = pojo.numberDataTypeConversion ?: NumberDataType.FLOAT,
        )
    }
}
