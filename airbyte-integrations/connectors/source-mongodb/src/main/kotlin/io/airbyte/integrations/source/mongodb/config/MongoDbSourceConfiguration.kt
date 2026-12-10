/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.config

import com.mongodb.AuthenticationMechanism
import com.mongodb.ConnectionString
import com.mongodb.MongoCredential
import com.mongodb.ServerAddress
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ConfigurationSpecificationSupplier
import io.airbyte.cdk.command.SourceConfiguration
import io.airbyte.cdk.command.SourceConfigurationFactory
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.DataChannelMedium.SOCKET
import io.airbyte.cdk.output.DataChannelMedium.STDIO
import io.airbyte.cdk.output.sockets.DATA_CHANNEL_PROPERTY_PREFIX
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.airbyte.integrations.source.mongodb.config.MongoDbSourceConfigurationSpecification as Spec
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.time.Duration

enum class MongoDbClusterType {
    ATLAS_REPLICA_SET,
    SELF_MANAGED_REPLICA_SET,
}

/** An enum whose entries are selected in the spec by a human-readable [specValue]. */
interface SpecEnum {
    val specValue: String
}

/** Resolves a spec string to an entry of [E]; throws a config error naming [property] otherwise. */
inline fun <reified E> parseSpecEnum(property: String, value: String): E
    where E : Enum<E>, E : SpecEnum =
    enumValues<E>().firstOrNull { it.specValue == value }
        ?: throw ConfigErrorException(
            "Invalid value '$value' for $property, expected one of ${enumValues<E>().map { it.specValue }}.",
        )

/** What to do when the persisted change stream resume token is no longer valid. */
enum class InvalidCdcCursorPositionBehavior(override val specValue: String) : SpecEnum {
    FAIL_SYNC("Fail sync"),
    RESYNC_DATA("Re-sync data"),
}

/** MongoDB-specific implementation of [SourceConfiguration]. */
data class MongoDbSourceConfiguration(
    val clusterType: MongoDbClusterType,
    /** Sanitized, see [MongoDbSourceConfigurationFactory.sanitizeConnectionString]. */
    val connectionString: String,
    val databases: List<String>,
    val username: String?,
    val password: String?,
    val authSource: String,
    val schemaEnforced: Boolean,
    val discoverSampleSize: Int,
    val discoverTimeout: Duration,
    val invalidCdcCursorPositionBehavior: InvalidCdcCursorPositionBehavior,
    override val maxSnapshotReadDuration: Duration?,
    override val maxConcurrency: Int,
    override val realHost: String,
    override val realPort: Int,
    /** MongoDB incremental syncs are CDC-only: READ always produces GLOBAL state. */
    override val global: Boolean = true,
    /** A collection scan is checkpointed and resumed every 10 minutes. */
    override val checkpointTargetInterval: Duration = DEFAULT_CHECKPOINT_TARGET_INTERVAL,
    override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(100L),
    /** SSH tunnels are not part of the MongoDB spec. */
    override val sshTunnel: SshTunnelMethodConfiguration? = null,
    override val sshConnectionOptions: SshConnectionOptions =
        SshConnectionOptions.fromAdditionalProperties(emptyMap()),
) : SourceConfiguration {

    /** `(username, password)` when both are configured, else null (no authentication). */
    val credential: Pair<String, String>?
        get() = if (username != null && password != null) username to password else null

    companion object {
        /**
         * The CDK cancels a snapshot round past this and resumes it after the checkpointed `_id`.
         */
        val DEFAULT_CHECKPOINT_TARGET_INTERVAL: Duration = Duration.ofMinutes(10)
    }

    /** Required to inject [MongoDbSourceConfiguration] directly. */
    @Factory
    private class MicronautFactory {
        @Singleton
        fun mongoDbSourceConfig(
            factory: SourceConfigurationFactory<Spec, MongoDbSourceConfiguration>,
            supplier: ConfigurationSpecificationSupplier<Spec>,
        ): MongoDbSourceConfiguration = factory.make(supplier.get())
    }
}

@Singleton
class MongoDbSourceConfigurationFactory
@Inject
constructor(
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.medium}") val dataChannelMedium: String,
    @Value("\${${DATA_CHANNEL_PROPERTY_PREFIX}.socket-paths}") val socketPaths: List<String>,
    /** Test hook: a shorter checkpoint target interval than the default (`0` = default). */
    @Value("\${airbyte.connector.extract.mongodb.checkpoint-target-interval-ms:0}")
    val checkpointTargetIntervalMs: Long,
) : SourceConfigurationFactory<Spec, MongoDbSourceConfiguration> {

    constructor() : this(STDIO.name, emptyList(), 0)

    private val log = KotlinLogging.logger {}

    /** Lets the user-facing [ConfigErrorException]s below through instead of the generic wrap. */
    override fun make(spec: Spec): MongoDbSourceConfiguration =
        try {
            makeWithoutExceptionHandling(spec)
        } catch (e: ConfigErrorException) {
            throw e
        } catch (e: Exception) {
            throw ConfigErrorException("Failed to build ConnectorConfiguration.", e)
        }

    override fun makeWithoutExceptionHandling(pojo: Spec): MongoDbSourceConfiguration {
        val databaseConfig: DatabaseConfigSpecification = pojo.databaseConfig
        val connectionString: String = sanitizeConnectionString(databaseConfig.connectionString)
        val parsed: ConnectionString =
            try {
                ConnectionString(connectionString)
            } catch (e: IllegalArgumentException) {
                throw ConfigErrorException("Invalid connection string: ${e.message}", e)
            }
        rejectUnsupportedAuthenticationMechanism(parsed)
        val firstHost = ServerAddress(parsed.hosts.first())

        val maxConcurrency: Int =
            when (DataChannelMedium.valueOf(dataChannelMedium)) {
                STDIO -> 1
                SOCKET -> socketPaths.size.coerceAtLeast(1)
            }
        log.info { "Effective concurrency: $maxConcurrency" }

        return MongoDbSourceConfiguration(
            clusterType =
                when (databaseConfig) {
                    is AtlasReplicaSetSpecification -> MongoDbClusterType.ATLAS_REPLICA_SET
                    is SelfManagedReplicaSetSpecification ->
                        MongoDbClusterType.SELF_MANAGED_REPLICA_SET
                },
            connectionString = connectionString,
            databases = databaseConfig.databases,
            username = databaseConfig.username,
            password = databaseConfig.password,
            authSource =
                databaseConfig.authSource?.takeIf { it.isNotBlank() } ?: Spec.DEFAULT_AUTH_SOURCE,
            schemaEnforced = databaseConfig.schemaEnforced ?: pojo.schemaEnforced ?: true,
            discoverSampleSize = pojo.discoverSampleSize ?: Spec.DEFAULT_DISCOVER_SAMPLE_SIZE,
            discoverTimeout =
                Duration.ofSeconds(
                    (pojo.discoverTimeoutSeconds ?: Spec.DEFAULT_DISCOVER_TIMEOUT_SECONDS).toLong(),
                ),
            invalidCdcCursorPositionBehavior =
                parseSpecEnum(
                    "invalid_cdc_cursor_position_behavior",
                    pojo.invalidCdcCursorPositionBehavior
                        ?: InvalidCdcCursorPositionBehavior.FAIL_SYNC.specValue,
                ),
            maxSnapshotReadDuration =
                Duration.ofHours(
                    (pojo.initialLoadTimeoutHours ?: Spec.DEFAULT_INITIAL_LOAD_TIMEOUT_HOURS)
                        .toLong(),
                ),
            maxConcurrency = maxConcurrency,
            realHost = firstHost.host,
            realPort = firstHost.port,
            checkpointTargetInterval =
                if (checkpointTargetIntervalMs > 0) Duration.ofMillis(checkpointTargetIntervalMs)
                else MongoDbSourceConfiguration.DEFAULT_CHECKPOINT_TARGET_INTERVAL,
        )
    }

    companion object {
        /** Placeholder that Atlas puts in copy-pasted connection strings. */
        const val CREDENTIALS_PLACEHOLDER = "<username>:<password>@"

        /** Trims whitespace, stray quotes and the Atlas `<username>:<password>@` placeholder. */
        fun sanitizeConnectionString(raw: String): String =
            raw.trim().replace("\"", "").replace(CREDENTIALS_PLACEHOLDER, "")

        /** Mechanisms that sign in with the username and password of the connection string. */
        private val passwordMechanisms: Set<AuthenticationMechanism> =
            setOf(
                AuthenticationMechanism.SCRAM_SHA_1,
                AuthenticationMechanism.SCRAM_SHA_256,
                AuthenticationMechanism.PLAIN,
            )

        /**
         * Rejects a connection string whose authentication mechanism does not sign in with
         * credentials from the connection string.
         * - No `authMechanism`, or one of [passwordMechanisms], is accepted.
         * - `MONGODB-AWS` is accepted only with an access key ID and a secret access key in the
         *   connection string. Without them the driver takes AWS credentials from the environment
         *   that runs the connector.
         * - Every other mechanism is rejected. `GSSAPI`, `MONGODB-X509` and `MONGODB-OIDC` sign in
         *   with a Kerberos login, a client certificate or a token of that environment.
         *
         * ```
         * authMechanism set? --no--> accepted
         *   | yes
         * password mechanism? --yes--> accepted
         *   | no
         * MONGODB-AWS with both keys? --yes--> accepted
         *   | no
         * rejected
         * ```
         */
        fun rejectUnsupportedAuthenticationMechanism(connectionString: ConnectionString) {
            // The driver returns null for a connection string without credentials or mechanism.
            val credential: MongoCredential? = connectionString.credential
            val mechanism: AuthenticationMechanism? = credential?.authenticationMechanism
            if (credential == null || mechanism == null || mechanism in passwordMechanisms) {
                return
            }

            if (mechanism == AuthenticationMechanism.MONGODB_AWS) {
                // The driver rejects an access key ID without a secret access key when it parses
                // the connection string, so the access key ID alone shows that both are present.
                val accessKeyId: String? = credential.userName
                if (accessKeyId != null) {
                    return
                }
                throw ConfigErrorException(
                    "The authentication mechanism 'MONGODB-AWS' needs an access key ID and a " +
                        "secret access key in the connection string.",
                )
            }

            throw ConfigErrorException(
                "The authentication mechanism '${mechanism.mechanismName}' is not supported. " +
                    "Remove authMechanism from the connection string.",
            )
        }
    }
}
