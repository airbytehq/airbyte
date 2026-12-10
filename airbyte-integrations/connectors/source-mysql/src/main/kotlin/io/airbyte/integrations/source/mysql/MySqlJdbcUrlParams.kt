/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mysql

import com.mysql.cj.conf.PropertyKey
import io.airbyte.cdk.ConfigErrorException

/**
 * Driver properties that the JDBC URL Params field does not accept: they make the driver read a
 * file or a URL on the machine that runs the connector, or load a class by name. The connector
 * needs none of them to read from MySQL.
 */
private val rejectedProperties: Set<PropertyKey> =
    setOf(
        // Files and URLs that the driver reads.
        PropertyKey.allowLoadLocalInfile,
        PropertyKey.allowLoadLocalInfileInPath,
        PropertyKey.allowUrlInLocalInfile,
        PropertyKey.clientCertificateKeyStoreUrl,
        PropertyKey.trustCertificateKeyStoreUrl,
        PropertyKey.idTokenFile,
        PropertyKey.ociConfigFile,
        PropertyKey.serverRSAPublicKeyFile,
        PropertyKey.xdevapiSslKeyStoreUrl,
        PropertyKey.xdevapiSslTrustStoreUrl,
        // A named set of driver properties, which the check cannot read.
        PropertyKey.useConfigs,
        // Named pipe connection: the driver opens the path as a local file.
        PropertyKey.PROTOCOL,
        PropertyKey.PATH,
        // Classes that the driver loads by name.
        PropertyKey.authenticationPlugins,
        PropertyKey.defaultAuthenticationPlugin,
        PropertyKey.authenticationOpenidConnectCallbackHandler,
        PropertyKey.authenticationWebAuthnCallbackHandler,
        PropertyKey.clientInfoProvider,
        PropertyKey.connectionLifecycleInterceptors,
        PropertyKey.exceptionInterceptors,
        PropertyKey.ha_loadBalanceStrategy,
        PropertyKey.loadBalanceExceptionChecker,
        PropertyKey.loadBalanceSQLExceptionSubclassFailover,
        PropertyKey.logger,
        PropertyKey.profilerEventHandler,
        PropertyKey.propertiesTransform,
        PropertyKey.queryInfoCacheFactory,
        PropertyKey.queryInterceptors,
        PropertyKey.serverConfigCacheFactory,
        PropertyKey.socketFactory,
        PropertyKey.xdevapiCompressionExtensions,
    )

// Change data capture hands the same parameters to Debezium under this prefix.
private const val DEBEZIUM_DATABASE_PREFIX = "database."
private val rejectedDebeziumNames: Set<String> =
    setOf(
        // The SSL properties of the binlog client, which the connector sets itself.
        MySqlSourceConfigurationFactory.DEBEZIUM_SSL_MODE,
        MySqlSourceConfigurationFactory.DEBEZIUM_SSL_TRUSTSTORE,
        MySqlSourceConfigurationFactory.DEBEZIUM_SSL_TRUSTSTORE_PASS,
        MySqlSourceConfigurationFactory.DEBEZIUM_SSL_KEYSTORE,
        MySqlSourceConfigurationFactory.DEBEZIUM_SSL_KEYSTORE_PASS,
        // Classes that Debezium loads by name.
        "database.jdbc.driver",
        "database.connection.factory.class",
    )

/**
 * Rejects a JDBC URL param in the restricted set. Every other name is accepted, including a name
 * that the driver does not know.
 * - A driver property in [rejectedProperties] is rejected. The name is resolved with the driver's
 *   own lookup, so an alias is rejected too, and the check follows the driver's rule for letter
 *   case.
 * - A name in [rejectedDebeziumNames], once Debezium adds its prefix, is rejected.
 */
internal fun rejectRestrictedJdbcUrlParam(name: String) {
    // fromValue comes from Java and returns null for a name the driver does not know.
    val property: PropertyKey? = PropertyKey.fromValue(name)
    if (
        property in rejectedProperties || DEBEZIUM_DATABASE_PREFIX + name in rejectedDebeziumNames
    ) {
        throw ConfigErrorException(
            "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
        )
    }
}
