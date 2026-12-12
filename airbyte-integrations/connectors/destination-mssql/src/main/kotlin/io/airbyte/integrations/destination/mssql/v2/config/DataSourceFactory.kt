/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import com.microsoft.sqlserver.jdbc.SQLServerDataSource
import com.zaxxer.hikari.HikariDataSource
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshKeyAuthTunnelMethod
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.createTunnelSession
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import javax.sql.DataSource
import org.apache.sshd.common.util.net.SshdSocketAddress

@Factory
class DataSourceFactory {

    @Singleton
    fun dataSource(config: MSSQLConfiguration): DataSource {
        val sqlServerDataSource = config.toSQLServerDataSource()
        val dataSource = HikariDataSource()
        dataSource.dataSource = sqlServerDataSource
        dataSource.connectionTimeout = 60000
        dataSource.connectionTestQuery = "SELECT 1"
        dataSource.maximumPoolSize = 10
        dataSource.minimumIdle = 0
        dataSource.idleTimeout = 60000
        dataSource.leakDetectionThreshold = 0
        return dataSource
    }
}

fun MSSQLConfiguration.toSQLServerDataSource(): SQLServerDataSource {
    val validatedHost = MssqlConnectionValidation.host(host)
    MssqlConnectionValidation.database(database)
    val parameters = MssqlConnectionValidation.jdbcParameters(jdbcUrlParams)
    MssqlConnectionValidation.validateDatabaseOverride(parameters, database)
    MssqlConnectionValidation.validateEndpointOverrides(parameters, validatedHost, port)
    val serverHost = validatedHost.substringBefore('\\')
    // Read the certificate before any tunnel opens, so a bad value fails fast.
    val trustStore =
        (sslMethod as? EncryptedVerify)
            ?.certificate
            ?.takeIf { it.isNotBlank() }
            ?.let(MssqlTrustStore::fromCertificates)
    data class HostAndPort(
        val host: String,
        val port: Int,
    )

    val hostAndPort: HostAndPort =
        if (ssh != null) {
            when (ssh) {
                is SshKeyAuthTunnelMethod,
                is SshPasswordAuthTunnelMethod -> {
                    val remote = SshdSocketAddress(serverHost, port)
                    val sshConnectionOptions: SshConnectionOptions =
                        SshConnectionOptions.fromAdditionalProperties(emptyMap())
                    val tunnel = createTunnelSession(remote, ssh, sshConnectionOptions)
                    HostAndPort(tunnel.address.hostName, tunnel.address.port)
                }
                else -> {
                    HostAndPort(serverHost, port)
                }
            }
        } else {
            HostAndPort(serverHost, port)
        }
    val connectionString =
        StringBuilder()
            .apply {
                append("jdbc:sqlserver://")

                when (sslMethod) {
                    is EncryptedVerify -> {
                        append(";encrypt=true")
                        sslMethod.hostNameInCertificate?.let {
                            append(
                                ";hostNameInCertificate=${MssqlConnectionValidation.jdbcUrlValue(it)}",
                            )
                        }
                    }
                    is EncryptedTrust -> {
                        append(";encrypt=true;trustServerCertificate=true")
                    }
                    is Unencrypted -> {
                        append(";encrypt=false")
                    }
                }

                parameters.forEach { (key, value) ->
                    if (
                        !key.equals("trustStorePassword", ignoreCase = true) &&
                            !key.equals("keyStoreSecret", ignoreCase = true) &&
                            !key.equals("clientKeyPassword", ignoreCase = true) &&
                            !key.equals("keyVaultProviderClientKey", ignoreCase = true) &&
                            !key.equals("accessToken", ignoreCase = true)
                    ) {
                        append(";$key=${MssqlConnectionValidation.jdbcUrlValue(value)}")
                    }
                }
            }
            .toString()

    // The hidden Trust Store Password setting is not used. JDBC URL Params cannot name a trust
    // store, so the driver would apply it to Java's own trust store and fail on any other value.
    val trustStorePassword =
        parameters.entries
            .lastOrNull { (key, _) -> key.equals("trustStorePassword", ignoreCase = true) }
            ?.value
    val keyStoreSecret =
        parameters.entries
            .lastOrNull { (key, _) -> key.equals("keyStoreSecret", ignoreCase = true) }
            ?.value
    val clientKeyPassword =
        parameters.entries.lastOrNull { (key, _) -> key.equals("clientKeyPassword", true) }?.value
    val keyVaultProviderClientKey =
        parameters.entries
            .lastOrNull { (key, _) -> key.equals("keyVaultProviderClientKey", true) }
            ?.value
    val accessToken =
        parameters.entries.lastOrNull { (key, _) -> key.equals("accessToken", true) }?.value
    return SQLServerDataSource().also {
        it.url = connectionString
        it.serverName = hostAndPort.host
        if ('\\' in validatedHost) it.instanceName = validatedHost.substringAfter('\\')
        it.portNumber = hostAndPort.port
        it.databaseName = database
        trustStorePassword?.let(it::setTrustStorePassword)
        keyStoreSecret?.let(it::setKeyStoreSecret)
        clientKeyPassword?.let(it::setClientKeyPassword)
        keyVaultProviderClientKey?.let(it::setKeyVaultProviderClientKey)
        accessToken?.let(it::setAccessToken)
        // JDBC URL Params cannot name a trust store, so this is the only one the driver gets.
        trustStore?.let { store ->
            it.trustStore = store.path
            it.trustStoreType = MssqlTrustStore.TYPE
            it.setTrustStorePassword(store.password)
        }
        it.user = user
        password?.let(it::setPassword)
    }
}

// Indirection to abstract the fact that we are leveraging micronaut to manage the datasource
// and avoid clients interacting directly with the application context to retrieve a datasource.
@Singleton
class MSSQLDataSourceFactory(private val applicationContext: ApplicationContext) {
    fun getDataSource(config: MSSQLConfiguration): DataSource =
        applicationContext.createBean(DataSource::class.java, config)

    fun disposeDataSource(dataSource: DataSource) {
        applicationContext.destroyBean(dataSource)
    }
}
