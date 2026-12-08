/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.bigquery

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.JdbcSourceConfiguration
import io.airbyte.cdk.command.SourceConfigurationFactory
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.DataChannelMedium.SOCKET
import io.airbyte.cdk.output.DataChannelMedium.STDIO
import io.airbyte.cdk.output.sockets.DATA_CHANNEL_PROPERTY_PREFIX
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.bigquery.readapi.BigQueryReadApiAvailability
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.util.Base64

private val log = KotlinLogging.logger {}

/**
 * BigQuery-specific implementation of [JdbcSourceConfiguration].
 *
 * The JDBC connection goes through Google's `google-cloud-bigquery-jdbc` driver; schema discovery
 * additionally uses the native `google-cloud-bigquery` client built from the same credentials (see
 * [BigQueryClientFactory]).
 */
data class BigQuerySourceConfiguration(
    val projectId: String,
    /** Contents of the service account key file. Never logged. */
    val credentialsJson: String,
    /** Configured `dataset_id`, or null to discover every dataset of the project. */
    val datasetId: String?,
    /**
     * The project in which the query jobs run and are billed: the configured `job_project_id`, or
     * [projectId] when unset. Tables are always referenced as `project.dataset.table`, so the data
     * project and the job project may differ.
     */
    val jobProjectId: String,
    /**
     * Whether tables are read through the BigQuery Storage Read API (`use_storage_read_api`, on by
     * default): base tables through the connector's own Read API partitions and the results of the
     * remaining queries through the JDBC driver's `EnableHighThroughputAPI`. Both need the BigQuery
     * Read Session User role; when the READ finds it missing ([readApiAvailability]) the connector
     * falls back to the standard query API for everything. Only ever true on Airbyte Cloud: the
     * Read API path is not offered on other deployments ([BigQuerySourceSpecificationExtender]).
     * Always false against the emulator, whose Storage Read API implementation is too partial to
     * serve the connector (goccy 0.8.1: one read stream per session, non-standard batch layout,
     * offsets ignored, crashes on REPEATED columns).
     */
    val useStorageReadApi: Boolean,
    /**
     * Base URL of a BigQuery API emulator (e.g. `http://localhost:9050`), or null to use the real
     * service. Test-only, see [BigQueryEmulator].
     */
    val emulatorHost: String?,
    override val jdbcUrlFmt: String,
    /** The JDBC properties without the Read API toggle; see [jdbcProperties]. */
    val baseJdbcProperties: Map<String, String>,
    override val maxConcurrency: Int,
    override val realHost: String,
    override val realPort: Int = DEFAULT_PORT,
    override val checkpointTargetInterval: Duration = DEFAULT_CHECKPOINT_TARGET_INTERVAL,
    override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(100L),
    /** BigQuery is reached over HTTPS; SSH tunnels are not part of the spec. */
    override val sshTunnel: SshTunnelMethodConfiguration = SshNoTunnelMethod,
    override val sshConnectionOptions: SshConnectionOptions =
        SshConnectionOptions.fromAdditionalProperties(emptyMap()),
    /** Whether the READ found the Storage Read API usable; shared with the read path. */
    val readApiAvailability: BigQueryReadApiAvailability = BigQueryReadApiAvailability(),
) : JdbcSourceConfiguration {

    /**
     * Computed on every connection: the JDBC driver reads query results through the Storage Read
     * API (`EnableHighThroughputAPI`) only while the API is enabled and available. It is never
     * enabled against the emulator (see [useStorageReadApi]).
     */
    override val jdbcProperties: Map<String, String>
        get() =
            if (useStorageReadApi && readApiAvailability.isAvailable) {
                baseJdbcProperties + (JDBC_ENABLE_HIGH_THROUGHPUT_API to "1")
            } else {
                baseJdbcProperties
            }

    /** No CDC: READ produces per-stream state. */
    override val global: Boolean = false
    override val maxSnapshotReadDuration: Duration? = null

    /** Datasets are the stream namespaces. Empty means every dataset of the project. */
    override val namespaces: Set<String> = setOfNotNull(datasetId)

    /**
     * Every SELECT is a BigQuery job, so probing each table with `SELECT ... LIMIT 0` during
     * discovery would be slow; table metadata is read with `tables.get` instead, which already
     * requires `bigquery.tables.get`.
     */
    override val checkPrivileges: Boolean = false

    /** Keeps the credentials out of logs. */
    override fun toString(): String =
        "BigQuerySourceConfiguration(projectId=$projectId, datasetId=$datasetId, " +
            "jobProjectId=$jobProjectId, useStorageReadApi=$useStorageReadApi, " +
            "readApiAvailable=${readApiAvailability.isAvailable}, emulatorHost=$emulatorHost, " +
            "jdbcUrlFmt=$jdbcUrlFmt, " +
            "jdbcProperties=${jdbcProperties.keys}, maxConcurrency=$maxConcurrency, " +
            "checkpointTargetInterval=$checkpointTargetInterval)"

    companion object {
        const val DEFAULT_PORT = 443
        const val BIGQUERY_API_HOST = "www.googleapis.com"
        const val BIGQUERY_API_URL = "https://$BIGQUERY_API_HOST/bigquery/v2:$DEFAULT_PORT"
        val DEFAULT_CHECKPOINT_TARGET_INTERVAL: Duration = Duration.ofMinutes(15)
        /** The driver property that fetches query results through the Storage Read API. */
        const val JDBC_ENABLE_HIGH_THROUGHPUT_API = "EnableHighThroughputAPI"
    }
}

@Singleton
class BigQuerySourceConfigurationFactory
@Inject
constructor(
    /**
     * The active CDK feature flags. [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT]
     * (`AIRBYTE_EDITION=CLOUD`) unlocks the Cloud-only settings, see
     * [BigQuerySourceSpecificationExtender].
     */
    val featureFlags: Set<FeatureFlag> = emptySet(),
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.medium}") val dataChannelMedium: String = STDIO.name,
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.socket-paths}")
    val socketPaths: List<String> = emptyList(),
    /** Shared with the Read API read path, which marks the API unavailable when not permitted. */
    val readApiAvailability: BigQueryReadApiAvailability = BigQueryReadApiAvailability(),
) :
    SourceConfigurationFactory<
        BigQuerySourceConfigurationSpecification,
        BigQuerySourceConfiguration,
    > {

    /**
     * The default implementation wraps every exception, including [ConfigErrorException], in a
     * generic "Failed to build ConnectorConfiguration." error, which hides the user-facing messages
     * thrown below. Let those through unchanged.
     */
    override fun make(spec: BigQuerySourceConfigurationSpecification): BigQuerySourceConfiguration =
        try {
            makeWithoutExceptionHandling(spec)
        } catch (e: ConfigErrorException) {
            throw e
        } catch (e: Exception) {
            throw ConfigErrorException("Failed to build ConnectorConfiguration.", e)
        }

    override fun makeWithoutExceptionHandling(
        pojo: BigQuerySourceConfigurationSpecification,
    ): BigQuerySourceConfiguration {
        val projectId: String =
            pojo.projectIdOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw ConfigErrorException("Missing required 'project_id' property.")
        val credentialsJson: String =
            pojo.credentialsJsonOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw ConfigErrorException("Missing required 'credentials_json' property.")
        val datasetId: String? = pojo.datasetId?.trim()?.takeIf { it.isNotEmpty() }
        val jobProjectId: String =
            pojo.jobProjectId?.trim()?.takeIf { it.isNotEmpty() } ?: projectId
        val emulatorHost: String? = BigQueryEmulator.hostOrNull()
        val serviceAccountKey: ServiceAccountKey? =
            if (emulatorHost == null) parseServiceAccountKey(credentialsJson) else null

        val maxDbConnections: Int? = pojo.maxDbConnections
        if (maxDbConnections != null && maxDbConnections <= 0) {
            throw ConfigErrorException(
                "'max_db_connections' must be a positive integer, got $maxDbConnections.",
            )
        }
        val cloud: Boolean = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
        // On Airbyte Cloud 'max_db_connections' always wins; otherwise one query at a time on
        // STDIO, and one query per socket in speed mode, like the other Bulk CDK sources.
        // Concurrent reads are not offered on other deployments: streams are read one at a time
        // whatever the configuration says (the spec shows the property disabled there, see
        // BigQuerySourceSpecificationExtender).
        val maxConcurrency: Int =
            if (!cloud) {
                BigQuerySourceSpecificationExtender.SELF_MANAGED_MAX_DB_CONNECTIONS
            } else {
                when (DataChannelMedium.valueOf(dataChannelMedium)) {
                    STDIO -> maxDbConnections ?: 1
                    SOCKET -> maxDbConnections ?: socketPaths.size.coerceAtLeast(1)
                }
            }
        if (!cloud && maxDbConnections != null && maxDbConnections != maxConcurrency) {
            log.warn {
                "'max_db_connections' ($maxDbConnections) is ignored: concurrent reads are only " +
                    "available on Airbyte Cloud."
            }
        }
        log.info {
            "Effective concurrency: $maxConcurrency (max_db_connections: $maxDbConnections, " +
                "data channel: $dataChannelMedium, sockets: ${socketPaths.size}, " +
                "Airbyte Cloud: $cloud)"
        }

        // The URL is logged by the CDK; secrets go into the JDBC properties instead. The driver's
        // ProjectId is the project that runs (and is billed for) the query jobs; the data project
        // only appears in the fully qualified table references of the generated SQL.
        // On Airbyte Cloud the Storage Read API is on by default: base tables are read through the
        // connector's own Read API partitions, and the JDBC driver fetches the results of the
        // remaining queries through it too (EnableHighThroughputAPI, added to the properties on
        // every connection by BigQuerySourceConfiguration.jdbcProperties while the API is
        // available). Never on other deployments, where the property is shown disabled (see
        // BigQuerySourceSpecificationExtender), and never against the emulator (test-only), whose
        // Storage Read API is too partial. Apache Arrow needs the JVM started with
        // '--add-opens=java.base/java.nio=ALL-UNNAMED' (baked into the image's JVM args).
        val useStorageReadApi: Boolean =
            if (cloud) {
                (pojo.useStorageReadApi ?: true) && serviceAccountKey != null
            } else {
                BigQuerySourceSpecificationExtender.SELF_MANAGED_USE_STORAGE_READ_API
            }
        if (!cloud && pojo.useStorageReadApi == true) {
            log.warn {
                "'use_storage_read_api' is ignored: the Storage Read API is only available on " +
                    "Airbyte Cloud."
            }
        }

        val readApiState: String =
            when {
                useStorageReadApi -> "ENABLED"
                !cloud -> "disabled (Airbyte Cloud only)"
                else -> "disabled"
            }
        log.info {
            "BigQuery Storage Read API (high-throughput reads): $readApiState " +
                "(use_storage_read_api=${pojo.useStorageReadApi})"
        }
        val jdbcUrlFmt: String
        val authJdbcProperties: Map<String, String>
        val realHost: String = BigQuerySourceConfiguration.BIGQUERY_API_HOST
        if (serviceAccountKey != null) {
            // OAuthType 0: service account. The driver only reads a key *file* (OAuthPvtKeyPath)
            // or the PEM private key together with the service account email; the key JSON
            // passed inline as OAuthPvtKey is rejected with "No valid credentials provided."
            // (verified against driver 1.4.0).
            jdbcUrlFmt =
                "jdbc:bigquery://${BigQuerySourceConfiguration.BIGQUERY_API_URL};" +
                    "ProjectId=$jobProjectId;OAuthType=0"
            authJdbcProperties =
                mapOf(
                    JDBC_SERVICE_ACCOUNT_EMAIL to serviceAccountKey.clientEmail,
                    JDBC_PRIVATE_KEY to serviceAccountKey.privateKey,
                )
        } else {
            // OAuthType 2: pre-generated token; the emulator does not authenticate requests.
            log.warn { "Connecting to the BigQuery emulator at $emulatorHost." }
            jdbcUrlFmt = "jdbc:bigquery://$emulatorHost;ProjectId=$jobProjectId;OAuthType=2"
            authJdbcProperties =
                mapOf(
                    "OAuthAccessToken" to BigQueryEmulator.DUMMY_ACCESS_TOKEN,
                    "EndpointOverrides" to "BIGQUERY=$emulatorHost",
                )
        }
        val jdbcProperties: Map<String, String> =
            mapOf("ProjectId" to jobProjectId, JDBC_DIAGNOSTIC_TELEMETRY to "0") +
                authJdbcProperties
        return BigQuerySourceConfiguration(
            projectId = projectId,
            credentialsJson = credentialsJson,
            datasetId = datasetId,
            jobProjectId = jobProjectId,
            useStorageReadApi = useStorageReadApi,
            emulatorHost = emulatorHost,
            jdbcUrlFmt = jdbcUrlFmt.replace("%", "%%"),
            baseJdbcProperties = jdbcProperties,
            maxConcurrency = maxConcurrency,
            realHost = realHost,
            readApiAvailability = readApiAvailability,
        )
    }

    /** The parts of a service account key that the JDBC driver needs. */
    data class ServiceAccountKey(val clientEmail: String, val privateKey: String)

    companion object {
        const val SERVICE_ACCOUNT_TYPE = "service_account"
        const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"

        /** JDBC property holding the service account email (`client_email`). */
        const val JDBC_SERVICE_ACCOUNT_EMAIL = "OAuthServiceAcctEmail"
        /** JDBC property holding the PEM-encoded PKCS#8 private key (`private_key`). */
        const val JDBC_PRIVATE_KEY = "OAuthPvtKey"
        /** Driver 1.7.0+ sends anonymous usage telemetry to Google unless this is "0". */
        const val JDBC_DIAGNOSTIC_TELEMETRY = "EnableDiagnosticTelemetry"

        /** Fails fast, with a precise message, on credentials the driver could not use. */
        fun parseServiceAccountKey(credentialsJson: String): ServiceAccountKey {
            val node: JsonNode =
                try {
                    Jsons.reader()
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(credentialsJson)
                } catch (_: Exception) {
                    throw ConfigErrorException("'credentials_json' is not valid JSON.")
                }

            if (!node.isObject) {
                throw ConfigErrorException("'credentials_json' must be a JSON object.")
            }
            if (
                node.get("type")?.isTextual != true ||
                    node.get("type").asText() != SERVICE_ACCOUNT_TYPE
            ) {
                throw ConfigErrorException("'credentials_json' has an invalid 'type'.")
            }
            val tokenUri = node.get("token_uri")
            if (
                tokenUri != null &&
                    (!tokenUri.isTextual ||
                        tokenUri.asText() !in
                            setOf(
                                GOOGLE_TOKEN_ENDPOINT,
                                "https://accounts.google.com/o/oauth2/token",
                            ))
            ) {
                throw ConfigErrorException("'credentials_json' has an invalid 'token_uri'.")
            }
            val universeDomain = node.get("universe_domain")
            // Google Auth uses Java String.trim(), which removes only characters up to U+0020.
            if (
                universeDomain != null &&
                    (!universeDomain.isTextual ||
                        (universeDomain.asText() != "googleapis.com" &&
                            universeDomain.asText().any { it > ' ' }))
            ) {
                throw ConfigErrorException("'credentials_json' has an invalid 'universe_domain'.")
            }
            fun required(property: String): String =
                node.get(property)?.asText()?.takeIf { it.isNotBlank() }
                    ?: throw ConfigErrorException(
                        "'credentials_json' is missing the '$property' property of a service account key.",
                    )
            val privateKey: String = required("private_key")
            validatePrivateKey(privateKey)
            return ServiceAccountKey(
                clientEmail = required("client_email"),
                privateKey = privateKey,
            )
        }

        /**
         * The JDBC driver reports any unusable key as "No valid credentials provided."; parsing the
         * PEM-encoded PKCS#8 key here gives the user a precise message instead.
         */
        fun validatePrivateKey(privateKeyPem: String) {
            val base64: String =
                privateKeyPem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .filterNot { it.isWhitespace() }
            try {
                val der: ByteArray = Base64.getDecoder().decode(base64)
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
            } catch (_: Exception) {
                throw ConfigErrorException("'credentials_json' has an invalid 'private_key'.")
            }
        }
    }
}

/**
 * Support for the `ghcr.io/goccy/bigquery-emulator` used by the tests. The emulator is selected
 * with the `BIGQUERY_EMULATOR_HOST` environment variable (the convention of Google's Go and Python
 * clients) or the `airbyte.source.bigquery.emulator-host` system property, which in-process tests
 * can set. Never set in production: credentials are not validated against an emulator.
 */
object BigQueryEmulator {
    const val ENV_VAR = "BIGQUERY_EMULATOR_HOST"
    const val SYSTEM_PROPERTY = "airbyte.source.bigquery.emulator-host"
    const val DUMMY_ACCESS_TOKEN = "emulator"

    fun hostOrNull(): String? =
        (System.getProperty(SYSTEM_PROPERTY) ?: System.getenv(ENV_VAR))
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }
}
