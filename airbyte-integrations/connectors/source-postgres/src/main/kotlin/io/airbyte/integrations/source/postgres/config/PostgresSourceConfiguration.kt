/*
 * Copyright (c) 2025 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.postgres.config

import com.azure.core.credential.AccessToken
import com.azure.core.credential.TokenRequestContext
import com.azure.identity.ClientSecretCredentialBuilder
import com.google.auth.oauth2.GoogleCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.CdcSourceConfiguration
import io.airbyte.cdk.command.ConfigurationSpecificationSupplier
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcSourceConfiguration
import io.airbyte.cdk.command.SourceConfiguration
import io.airbyte.cdk.command.SourceConfigurationFactory
import io.airbyte.cdk.jdbc.SSLCertificateUtils
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.DataChannelMedium.SOCKET
import io.airbyte.cdk.output.DataChannelMedium.STDIO
import io.airbyte.cdk.output.sockets.DATA_CHANNEL_PROPERTY_PREFIX
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.io.IOException
import java.net.MalformedURLException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.UUID
import org.postgresql.PGProperty.CONNECT_TIMEOUT
import org.postgresql.PGProperty.PREPARE_THRESHOLD
import org.postgresql.PGProperty.TCP_KEEP_ALIVE
import org.postgresql.jdbc.SslMode.ALLOW
import org.postgresql.jdbc.SslMode.DISABLE
import org.postgresql.jdbc.SslMode.PREFER
import org.postgresql.jdbc.SslMode.REQUIRE
import org.postgresql.jdbc.SslMode.VERIFY_CA
import org.postgresql.jdbc.SslMode.VERIFY_FULL

private val log = KotlinLogging.logger {}

/** Postgres-specific implementation of [SourceConfiguration] */
data class PostgresSourceConfiguration(
    override val realHost: String,
    override val realPort: Int,
    override val sshTunnel: SshTunnelMethodConfiguration?,
    override val sshConnectionOptions: SshConnectionOptions,
    override val jdbcUrlFmt: String,
    override val jdbcProperties: Map<String, String>,
    val database: String,
    override val namespaces: Set<String>,
    val incrementalConfiguration: IncrementalConfiguration,
    override val maxConcurrency: Int,
    override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(100L),
    override val checkpointTargetInterval: Duration,
    override val checkPrivileges: Boolean,
    override val debeziumHeartbeatInterval: Duration = Duration.ofSeconds(10),
) : JdbcSourceConfiguration, CdcSourceConfiguration {
    val cdc: CdcIncrementalConfiguration? = incrementalConfiguration as? CdcIncrementalConfiguration

    override val global: Boolean = cdc != null
    override val maxSnapshotReadDuration: Duration? = cdc?.initialLoadTimeout

    /** Required to inject [PostgresSourceConfiguration] directly. */
    @Factory
    private class MicronautFactory {
        @Singleton
        fun postgresSourceConfig(
            factory:
                SourceConfigurationFactory<
                    PostgresSourceConfigurationSpecification,
                    PostgresSourceConfiguration,
                >,
            supplier: ConfigurationSpecificationSupplier<PostgresSourceConfigurationSpecification>,
        ) = factory.make(supplier.get())
    }
}

sealed interface IncrementalConfiguration

data object UserDefinedCursorIncrementalConfiguration : IncrementalConfiguration

data object XminIncrementalConfiguration : IncrementalConfiguration

data class CdcIncrementalConfiguration(
    val initialLoadTimeout: Duration,
    val shutdownTimeout: Duration,
    val replicationSlot: String,
    val publication: String,
    val debeziumCommitsLsn: Boolean,
    val heartbeatActionQuery: String?,
    val airbyteHeartbeatTimeout: Duration,
    // TODO: Support this configuration:
    //  initial waiting time in seconds
    //  size of the queue
) : IncrementalConfiguration

@Singleton
class PostgresSourceConfigurationFactory
@Inject
constructor(
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.medium}") val dataChannelMedium: String = STDIO.name,
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.socket-paths}")
    val socketPaths: List<String> = emptyList(),
    private val featureFlags: Set<FeatureFlag> = emptySet(),
) :
    SourceConfigurationFactory<
        PostgresSourceConfigurationSpecification,
        PostgresSourceConfiguration,
    > {

    constructor() : this(STDIO.name, emptyList())

    override fun makeWithoutExceptionHandling(
        pojo: PostgresSourceConfigurationSpecification,
    ): PostgresSourceConfiguration {
        val iamAuthentication = cloudSqlIamAuthentication(pojo)
        val realHost: String = pojo.host
        val realPort: Int = pojo.port
        val jdbcProperties = mutableMapOf<String, String>()
        jdbcProperties["user"] =
            iamAuthentication?.username
                ?: pojo.username?.takeIf(String::isNotBlank)
                ?: throw ConfigErrorException("Enter the PostgreSQL database username.")
        if (iamAuthentication == null) {
            passwordOrToken(pojo)?.let { jdbcProperties["password"] = it }
        }

        // Parse URL parameters.
        val pattern = "^([^=]+)=(.*)$".toRegex()
        for (pair in (pojo.jdbcUrlParams ?: "").trim().split("&".toRegex())) {
            if (pair.isBlank()) {
                continue
            }
            val result: MatchResult? = pattern.matchEntire(pair)
            if (result == null) {
                log.warn { "ignoring invalid JDBC URL param '$pair'" }
            } else {
                val key: String = result.groupValues[1].trim()
                if (
                    key.equals(CloudSqlIamAuthenticationPlugin.PROVIDER_ID, ignoreCase = true) ||
                        (iamAuthentication != null &&
                            iamAuthenticationProperties.any { key.equals(it, ignoreCase = true) })
                ) {
                    throw ConfigErrorException(
                        "Remove authentication overrides from JDBC URL Params when configuring Cloud SQL IAM authentication.",
                    )
                }
                val urlEncodedValue: String = result.groupValues[2].trim()
                jdbcProperties[key] = URLDecoder.decode(urlEncodedValue, StandardCharsets.UTF_8)
            }
        }

        // Configure SSH tunneling.
        val sshTunnel: SshTunnelMethodConfiguration? = pojo.getTunnelMethodValue()
        val sshOpts: SshConnectionOptions =
            SshConnectionOptions.fromAdditionalProperties(
                pojo.additionalPropertiesMap ?: emptyMap(),
            )

        val sslJdbcProperties: Map<String, String> = pojo.getEncryptionValue()!!.jdbcProperties()
        jdbcProperties.putAll(sslJdbcProperties)
        log.info { "SSL mode: ${sslJdbcProperties["sslmode"]}" }

        applyDefaultJdbcProperties(jdbcProperties)

        // Configure cursor.
        val incremental: IncrementalConfiguration =
            fromIncrementalSpec(pojo.getIncrementalConfigurationSpecificationValue())

        var encodedDatabaseName = URLEncoder.encode(pojo.database, StandardCharsets.UTF_8.name())

        // Build JDBC URL.
        val jdbcUrlFmt = "jdbc:postgresql://%s:%d/$encodedDatabaseName"

        // Internal configuration settings.
        val checkpointTargetInterval: Duration =
            Duration.ofSeconds(pojo.checkpointTargetIntervalSeconds?.toLong() ?: 0)
        if (!checkpointTargetInterval.isPositive) {
            throw ConfigErrorException("Checkpoint Target Interval should be positive")
        }

        val maxDBConnections: Int? = pojo.maxDbConnections

        log.info { "maxDBConnections: $maxDBConnections. socket paths: ${socketPaths.size}" }

        // If max_db_connections is set, we use it.
        // Otherwise, we use the number of socket paths provided for speed mode
        // Or 1 for legacy mode
        val maxConcurrency: Int =
            when (DataChannelMedium.valueOf(dataChannelMedium)) {
                STDIO -> maxDBConnections ?: 1
                SOCKET -> maxDBConnections ?: socketPaths.size
            }
        log.info { "Effective concurrency: $maxConcurrency" }

        val namespaces: Set<String> =
            pojo.schemas?.filter { it.isNotBlank() }?.toSet()?.takeUnless { it.isEmpty() }
                ?: setOf()

        if (iamAuthentication != null) {
            jdbcProperties.putAll(CloudSqlIamAuthenticationPlugin.register(iamAuthentication))
        }
        return PostgresSourceConfiguration(
            realHost = realHost,
            realPort = realPort,
            sshTunnel = sshTunnel,
            sshConnectionOptions = sshOpts,
            jdbcUrlFmt = jdbcUrlFmt,
            jdbcProperties = jdbcProperties,
            database = pojo.database,
            namespaces = namespaces,
            incrementalConfiguration = incremental,
            maxConcurrency = maxConcurrency,
            checkpointTargetInterval = checkpointTargetInterval,
            checkPrivileges = pojo.checkPrivileges ?: true,
        )
    }

    private fun applyDefaultJdbcProperties(jdbcProperties: MutableMap<String, String>) {
        jdbcProperties.putIfAbsent(
            CONNECT_TIMEOUT.getName(),
            CONNECT_TIMEOUT.defaultValue.toString(),
        )
        jdbcProperties.putIfAbsent(PREPARE_THRESHOLD.getName(), "0")
        jdbcProperties.putIfAbsent(TCP_KEEP_ALIVE.getName(), "true")
    }

    private fun fromIncrementalSpec(
        incrementalSpec: IncrementalConfigurationSpecification,
    ): IncrementalConfiguration =
        when (incrementalSpec) {
            StandardReplicationMethodConfigurationSpecification ->
                UserDefinedCursorIncrementalConfiguration
            XminReplicationMethodConfigurationSpecification -> XminIncrementalConfiguration
            is CdcReplicationMethodConfigurationSpecification -> {
                val initialLoadTimeout: Duration =
                    // TODO: Default value is duplicated here and in ConfigurationSpecification
                    Duration.ofHours(incrementalSpec.initialLoadTimeoutHours?.toLong() ?: 8)
                val initialWaitingDuration =
                    // TODO: Default value is duplicated here and in ConfigurationSpecification
                    Duration.ofSeconds(incrementalSpec.initialWaitingSeconds?.toLong() ?: 1200)
                val shutdownTimeout: Duration =
                    // TODO: Default value is duplicated here and in ConfigurationSpecification
                    Duration.ofSeconds(
                        incrementalSpec.debeziumShutdownTimeoutSeconds?.toLong() ?: 60,
                    )
                CdcIncrementalConfiguration(
                    initialLoadTimeout = initialLoadTimeout,
                    shutdownTimeout = shutdownTimeout,
                    replicationSlot = incrementalSpec.replicationSlot,
                    publication = incrementalSpec.publication,
                    debeziumCommitsLsn = incrementalSpec.lsnCommitBehavior == "While reading Data",
                    heartbeatActionQuery = incrementalSpec.heartbeatActionQuery,
                    airbyteHeartbeatTimeout = initialWaitingDuration,
                )
            }
        }

    private fun EncryptionSpecification.jdbcProperties(): Map<String, String> {
        //    private fun fromEncryptionSpec(encryptionSpec: EncryptionSpecification): Map<String,
        // String> {
        val extraJdbcProperties: MutableMap<String, String> = mutableMapOf()
        val sslData: SslData =
            when (this) {
                is EncryptionDisable -> SslData(DISABLE.value)
                is EncryptionAllow -> SslData(ALLOW.value)
                is EncryptionPrefer -> SslData(PREFER.value)
                is EncryptionRequire -> SslData(REQUIRE.value)
                is SslVerifyCertificate ->
                    SslData(
                        mode = VERIFY_CA.value,
                        caCertificate = sslCertificate,
                        clientCertificate = sslClientCertificate,
                        clientKey = sslClientKey,
                        keyStorePassword = sslClientPassword,
                    )
                is SslVerifyFull ->
                    SslData(
                        mode = VERIFY_FULL.value,
                        caCertificate = sslCertificate,
                        clientCertificate = sslClientCertificate,
                        clientKey = sslClientKey,
                        keyStorePassword = sslClientPassword,
                    )
            }
        extraJdbcProperties[SSL_MODE] = sslData.mode
        if (sslData.caCertificate.isNullOrBlank()) {
            // if CA cert is not available - done
            return extraJdbcProperties
        }
        val password: String =
            sslData.keyStorePassword.takeUnless { it.isNullOrBlank() }
                ?: UUID.randomUUID().toString()

        extraJdbcProperties[CLIENT_KEY_STORE_PASS] = password
        // Save CA certificate to a temporary file
        val caCertFileURI: URI = saveCACertificate {
            val caCertFile = Files.createTempFile(null, null)
            Files.write(caCertFile, sslData.caCertificate.toByteArray(StandardCharsets.UTF_8))
                .also { it.toFile().deleteOnExit() }
        }
        extraJdbcProperties[TRUST_KEY_STORE_URL] = Paths.get(caCertFileURI).toString()

        if (sslData.clientCertificate.isNullOrBlank() || sslData.clientKey.isNullOrBlank()) {
            // if Client cert is not available - done
            return extraJdbcProperties
        }
        // Make keystore for Client cert with given password or generate a new password.
        val clientCertKeyStoreUrl: URL =
            buildKeyStore("client") {
                SSLCertificateUtils.keyStoreFromClientCertificate(
                    sslData.clientCertificate,
                    sslData.clientKey,
                    password,
                    directory = Files.createTempDirectory("ssl-keystore").toString(),
                )
            }
        extraJdbcProperties[CLIENT_KEY_STORE_URL] =
            Paths.get(clientCertKeyStoreUrl.toURI()).toString()
        return extraJdbcProperties
    }

    private data class SslData(
        val mode: String,
        val caCertificate: String? = null,
        val clientCertificate: String? = null,
        val clientKey: String? = null,
        val keyStorePassword: String? = null,
    )

    private fun buildKeyStore(kind: String, uriSupplier: () -> URI): URL {
        val keyStoreUri: URI =
            try {
                uriSupplier()
            } catch (ex: Exception) {
                throw ConfigErrorException("Failed to create keystore for $kind certificate", ex)
            }
        val keyStoreUrl: URL =
            try {
                keyStoreUri.toURL()
            } catch (ex: MalformedURLException) {
                throw ConfigErrorException("Unable to get a URL for $kind key store", ex)
            }
        log.debug { "URL for $kind certificate keystore is $keyStoreUrl" }
        return keyStoreUrl
    }

    private fun saveCACertificate(uriSupplier: () -> Path): URI {
        val caCertPath: Path =
            try {
                uriSupplier()
            } catch (ex: Exception) {
                throw ConfigErrorException("Failed to create CA certificate file", ex)
            }
        val caCertUrl: URI =
            try {
                caCertPath.toUri()
            } catch (ex: MalformedURLException) {
                throw ConfigErrorException("Unable to get a URI for certificate file", ex)
            }
        log.debug { "URI for certificate file is $caCertUrl" }
        return caCertUrl
    }

    companion object {
        const val TRUST_KEY_STORE_URL: String = "sslrootcert"
        const val CLIENT_KEY_STORE_URL: String = "sslkey"
        const val CLIENT_KEY_STORE_PASS: String = "sslpassword"
        const val SSL_MODE: String = "sslmode"
        private val iamAuthenticationProperties =
            setOf(
                "password",
                "user",
                CloudSqlIamAuthenticationPlugin.pluginProperty,
            )
    }

    private fun passwordOrToken(pojo: PostgresSourceConfigurationSpecification): String? {
        if (pojo.servicePrincipalAuth ?: false) {
            val credential =
                ClientSecretCredentialBuilder()
                    .clientId(pojo.entraClientId)
                    .clientSecret(pojo.password)
                    .tenantId(pojo.entraTenantId)
                    .build()

            val tokenRequestContext =
                TokenRequestContext()
                    .addScopes("https://ossrdbms-aad.database.windows.net/.default")

            val accessToken: AccessToken =
                credential.getToken(tokenRequestContext).retry(3L).blockOptional().orElseThrow {
                    RuntimeException("Failed to retrieve token for Entra service principal")
                }

            return accessToken.token
        } else return pojo.password
    }

    private fun cloudSqlIamAuthentication(
        pojo: PostgresSourceConfigurationSpecification,
    ): CloudSqlIamAuthentication? {
        if (pojo.cloudSqlIamAuth != true) return null
        if (pojo.servicePrincipalAuth == true) {
            throw ConfigErrorException(
                "Choose either Google Cloud SQL IAM authentication or Azure Entra service principal authentication, not both.",
            )
        }
        val keyJson = pojo.cloudSqlServiceAccountKeyJson?.takeIf(String::isNotBlank)
        if (keyJson == null && FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags) {
            throw ConfigErrorException(
                "Enter a Google Cloud Service Account Key JSON on Airbyte-hosted data planes. " +
                    "Application Default Credentials are only available on self-managed or Flex data planes.",
            )
        }
        val credentials =
            if (keyJson != null) {
                cloudSqlServiceAccountCredentials(keyJson)
            } else {
                try {
                    GoogleCredentials.getApplicationDefault()
                } catch (_: IOException) {
                    throw ConfigErrorException(
                        "Airbyte could not load Application Default Credentials. Configure a Google identity on the data plane or enter a service account key.",
                    )
                }
            }
        return CloudSqlIamAuthentication(credentials, pojo.username)
    }
}
