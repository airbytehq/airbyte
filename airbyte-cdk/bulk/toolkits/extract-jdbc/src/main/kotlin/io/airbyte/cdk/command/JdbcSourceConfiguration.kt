/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton

/** Subtype of [SourceConfiguration] for JDBC sources. */
interface JdbcSourceConfiguration : SourceConfiguration {
    /**
     * JDBC URL format string with placeholders for the host and port. These are dynamically
     * assigned by SSH tunnel port forwarding, if applicable.
     */
    val jdbcUrlFmt: String

    /**
     * Driver properties that the connector sets itself: username, password, TLS settings and any
     * other connector-chosen values.
     */
    val connectorJdbcProperties: Map<String, String>

    /** The raw `jdbc_url_params` value of the user's configuration, or `null` when it is unset. */
    val jdbcUrlParams: String?

    /**
     * Names that [jdbcUrlParams] may set on Airbyte Cloud, in addition to
     * [JdbcUrlParams.GLOBAL_ALLOWED]. A connector that accepts no other names returns an empty set.
     * See [JdbcUrlParams.parse].
     */
    val allowedJdbcUrlParams: Set<String>

    /** The active feature flags. [allowedJdbcUrlParams] is enforced only on Airbyte Cloud. */
    val featureFlags: Set<FeatureFlag>

    /**
     * What happens on Airbyte Cloud when [jdbcUrlParams] has a name outside [allowedJdbcUrlParams]:
     * [JdbcUrlParams.Enforcement.FAIL] refuses the configuration, and
     * [JdbcUrlParams.Enforcement.IGNORE_AND_WARN] ignores those names, so they are not in
     * [jdbcProperties], and logs a warning.
     */
    val jdbcUrlParamsEnforcement: JdbcUrlParams.Enforcement

    /**
     * Properties map passed along to the JDBC driver, and to Debezium by the CDC connectors.
     *
     * The CDK builds it from [connectorJdbcProperties] and the pairs of [jdbcUrlParams], parsed by
     * [JdbcUrlParams.parse]. A user pair replaces a connector property of the same name, as the
     * connectors' own parsing did. On Airbyte Cloud a name outside [allowedJdbcUrlParams] is
     * handled as [jdbcUrlParamsEnforcement] says. Connectors do not override this property.
     */
    val jdbcProperties: Map<String, String>
        get() =
            connectorJdbcProperties +
                JdbcUrlParams.parse(
                    jdbcUrlParams,
                    allowedJdbcUrlParams,
                    featureFlags,
                    jdbcUrlParamsEnforcement,
                )

    /** Namespaces for the connector to consider. Empty means all namespaces. */
    val namespaces: Set<String>

    /** When set, each table is queried individually to check for SELECT privileges. */
    val checkPrivileges: Boolean
        get() = true

    /** Optional table filtering configuration for fine-grained table selection. */
    val tableFilters: List<TableFilter>
        get() = emptyList()

    /**
     * Micronaut factory which glues [ConfigurationSpecificationSupplier] and
     * [SourceConfigurationFactory] together to produce a [JdbcSourceConfiguration] singleton.
     */
    @Factory
    private class MicronautFactory {
        @Singleton
        fun <I : ConfigurationSpecification> jdbcSourceConfig(
            pojoSupplier: ConfigurationSpecificationSupplier<I>,
            factory: SourceConfigurationFactory<I, out JdbcSourceConfiguration>,
        ): JdbcSourceConfiguration = factory.make(pojoSupplier.get())
    }

    companion object {
        /**
         * Validates that all schemas referenced in table filters are present in the configured
         * schemas list.
         *
         * @param configuredSchemas The set of schemas configured for the connector
         * @param tableFilters The list of table filters to validate
         * @throws ConfigErrorException if any filter references a schema not in configuredSchemas
         */
        fun validateTableFilters(configuredSchemas: Set<String>, tableFilters: List<TableFilter>) {
            if (tableFilters.isEmpty()) return
            if (configuredSchemas.isEmpty()) return

            val configuredSchemasUpper = configuredSchemas.map { it.uppercase() }.toSet()
            val filterSchemas = tableFilters.map { it.schemaName.uppercase() }.toSet()
            val invalidSchemas = filterSchemas - configuredSchemasUpper

            if (invalidSchemas.isNotEmpty()) {
                throw ConfigErrorException(
                    "Table filters reference schemas not in configured schemas list: $invalidSchemas. " +
                        "Configured schemas: $configuredSchemas",
                )
            }
        }
    }
}
