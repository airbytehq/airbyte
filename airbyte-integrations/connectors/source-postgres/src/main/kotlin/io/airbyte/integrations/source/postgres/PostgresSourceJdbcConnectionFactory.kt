/*
 * Copyright (c) 2025 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.postgres

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ConnectorErrorException
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.output.ExceptionClassifier
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.integrations.source.postgres.config.CloudSqlIamAuthenticationPlugin
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Primary
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import org.postgresql.PGConnection
import org.postgresql.PGProperty
import org.postgresql.util.PSQLException

@Singleton
@Primary
class PostgresSourceJdbcConnectionFactory(pgConfig: PostgresSourceConfiguration) :
    JdbcConnectionFactory(pgConfig) {
    private val log = KotlinLogging.logger {}

    companion object {
        private const val USER = "user"
        private const val PASSWORD = "password"
        private val SSL_PROPERTIES =
            listOf(
                PGProperty.SSL,
                PGProperty.SSL_MODE,
                PGProperty.SSL_ROOT_CERT,
                PGProperty.SSL_CERT,
                PGProperty.SSL_KEY,
                PGProperty.SSL_PASSWORD,
                PGProperty.SSL_PASSWORD_CALLBACK,
                PGProperty.SSL_FACTORY,
                PGProperty.SSL_FACTORY_ARG,
                PGProperty.SSL_HOSTNAME_VERIFIER,
                PGProperty.SSL_NEGOTIATION,
                PGProperty.SSL_RESPONSE_TIMEOUT,
            )
    }

    val replicationProps: Map<String, String> = buildMap {
        put("assumeMinServerVersion", "9.4")
        put("ApplicationName", "Airbyte CDC Streaming")
        put("replication", "database")
        // replication protocol only supports simple query mode
        put("preferQueryMode", "simple")
        put(USER, config.jdbcProperties[USER]!!)
        // Password is optional
        config.jdbcProperties[PASSWORD]?.also { put(PASSWORD, it) }
        config.jdbcProperties[CloudSqlIamAuthenticationPlugin.PROVIDER_ID]?.let { id ->
            put(CloudSqlIamAuthenticationPlugin.PROVIDER_ID, id)
            val pluginProperty = CloudSqlIamAuthenticationPlugin.pluginProperty
            put(pluginProperty, config.jdbcProperties.getValue(pluginProperty))
            for (property in SSL_PROPERTIES) {
                val key = property.getName()
                config.jdbcProperties[key]?.let { put(key, it) }
            }
        }
    }

    override fun get(): Connection {
        // Setting autoCommit to false in pg jdbc allows the driver to start returning result before
        // the entire result set is received from the server. This improves performance and memory
        // consumption when fetching large result sets.
        return super.get().also { it.autoCommit = false }
    }

    fun getReplication(): PGConnection {
        val tunnelSession: TunnelSession = ensureTunnelSession()
        log.info { "Creating a replication connection." }
        val jdbcUrl: String =
            String.format(
                config.jdbcUrlFmt,
                tunnelSession.address.hostName,
                tunnelSession.address.port,
            )
        val props = Properties().apply { putAll(replicationProps) }

        val connection: Connection
        try {
            connection = DriverManager.getConnection(jdbcUrl, props)!!
        } catch (exception: PSQLException) {
            val authError = ExceptionClassifier.unwind(exception) { it is ConnectorErrorException }
            if (authError is ConnectorErrorException) throw authError
            if ("42501" == exception.sqlState) { // insufficient_privilege
                throw ConfigErrorException(
                    "User '${replicationProps[USER]}' does not have sufficient privileges for " +
                        "CDC replication. Please read the docs and add required privileges.",
                )
            }
            throw ConfigErrorException(
                "Unexpected failure while creating replication connection.",
                exception,
            )
        }

        log.info { "Validating replication connection." }
        validateReplicationConnection(connection)

        return connection.unwrap(PGConnection::class.java)
    }

    private fun validateReplicationConnection(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeQuery("IDENTIFY_SYSTEM").use { resultSet ->
                if (!resultSet!!.next()) {
                    throw ConfigErrorException(
                        "The DB connection is not a valid replication connection",
                    )
                }
            }
        }
    }
}
