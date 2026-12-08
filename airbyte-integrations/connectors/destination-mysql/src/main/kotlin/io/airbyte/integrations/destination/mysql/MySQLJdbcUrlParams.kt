/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mysql

import com.mysql.cj.conf.PropertyKey
import io.airbyte.commons.exceptions.ConfigErrorException

/**
 * Driver properties that the JDBC URL Params field does not accept: they make the driver read a
 * file or a URL of its own machine, or load a class by name. The connector sets the ones it needs
 * itself.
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
        // Named pipe connection: the driver opens the path as a local file.
        PropertyKey.PROTOCOL,
        PropertyKey.PATH,
        // A named set of driver properties, which the check cannot read.
        PropertyKey.useConfigs,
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

/**
 * Rejects JDBC URL params in the restricted set. Every other name is accepted, including a name
 * that the driver does not know.
 *
 * Each name is resolved with the driver's own lookup, so an alias of a rejected property is
 * rejected too, and the check follows the driver's rule for letter case.
 */
internal fun rejectRestrictedJdbcUrlParams(jdbcUrlParams: String) {
    for (pair in jdbcUrlParams.split("&")) {
        val name = pair.substringBefore("=").trim()
        // fromValue comes from Java and returns null for a name the driver does not know.
        val property: PropertyKey? = PropertyKey.fromValue(name)
        if (property in rejectedProperties) {
            throw ConfigErrorException(
                "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
            )
        }
    }
}
