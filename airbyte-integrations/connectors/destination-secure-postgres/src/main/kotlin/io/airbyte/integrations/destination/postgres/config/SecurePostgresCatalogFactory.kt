/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.config

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.Operation
import io.airbyte.cdk.load.command.DefaultDestinationCatalogFactory
import io.airbyte.cdk.load.command.DestinationCatalog
import io.airbyte.cdk.load.command.DestinationStreamFactory
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.schema.TableNameResolver
import io.airbyte.integrations.destination.postgres.encryption.*
import io.airbyte.integrations.destination.postgres.schema.EncryptionSchemaRewriter
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import java.nio.file.Path

data class CompiledEncryptionCatalog(
    val catalog: DestinationCatalog,
    val plans: Map<StreamIdentity, EncryptionPlan>,
    val registry: ProfileRegistry,
    val sourceSchemas: Map<StreamIdentity, JsonNode> = emptyMap(),
    val rawTablesOnly: Boolean = false,
)

/** Shared immutable compilation result; no per-record policy parsing or KMS calls. */
@Singleton
class EncryptionPlanStore {
    @Volatile private var compiled: CompiledEncryptionCatalog? = null

    fun install(value: CompiledEncryptionCatalog) {
        compiled = value
    }

    fun get(): CompiledEncryptionCatalog =
        compiled ?: error("Encryption catalog is not initialized")
}

@Factory
class SecurePostgresCatalogFactory {
    @Singleton
    @Requires(property = Operation.PROPERTY, notEquals = "check")
    @Replaces(value = DestinationCatalog::class, factory = DefaultDestinationCatalogFactory::class)
    fun syncCatalog(
        catalog: ConfiguredAirbyteCatalog,
        streamFactory: DestinationStreamFactory,
        tableNameResolver: TableNameResolver,
        namespaceMapper: NamespaceMapper,
        config: PostgresConfiguration,
        store: EncryptionPlanStore,
    ): DestinationCatalog {
        // Stateless upstream helper, instantiated directly to avoid injecting a replaced bean.
        val baseline =
            DefaultDestinationCatalogFactory()
                .syncCatalog(catalog, streamFactory, tableNameResolver, namespaceMapper)
        val settings = config.encryption
        if (settings?.enabled != true) return baseline
        val loader = EncryptionArtifactsLoader()
        fun mounted(name: String): Path {
            val path = System.getenv(name)
            requireConfig(!path.isNullOrBlank(), "Missing mounted encryption artifact: $name")
            return Path.of(path!!)
        }
        val registry = loader.profiles(mounted("AIRBYTE_ENCRYPTION_PROFILES_PATH"))
        val result = compile(baseline, settings, registry, catalog, config.legacyRawTablesOnly)
        store.install(result)
        return result.catalog
    }

    fun compile(
        catalog: DestinationCatalog,
        settings: EncryptionSpecification,
        registry: ProfileRegistry,
        sourceCatalog: ConfiguredAirbyteCatalog? = null,
        rawTablesOnly: Boolean = false,
    ): CompiledEncryptionCatalog {
        val plans = EncryptionPolicyResolver(settings, registry).compile(catalog.streams)
        val tables = catalog.streams.map { it.tableSchema.tableNames.finalTableName }
        requireConfig(
            tables.none { it == null } && tables.distinct().size == tables.size,
            "Incomplete or colliding encrypted table mapping",
        )
        val rewriter = EncryptionSchemaRewriter()
        val streams =
            catalog.streams.map { stream ->
                val key =
                    StreamIdentity(
                        stream.unmappedDescriptor.namespace,
                        stream.unmappedDescriptor.name,
                    )
                rewriter.rewrite(stream, plans.getValue(key), rawTablesOnly = rawTablesOnly)
            }
        val sourceSchemas =
            sourceCatalog?.streams?.associate {
                StreamIdentity(it.stream.namespace, it.stream.name) to
                    it.stream.jsonSchema.deepCopy<JsonNode>()
            } ?: emptyMap()
        return CompiledEncryptionCatalog(
            DestinationCatalog(streams),
            plans.toMap(),
            registry,
            sourceSchemas,
            rawTablesOnly,
        )
    }
}
