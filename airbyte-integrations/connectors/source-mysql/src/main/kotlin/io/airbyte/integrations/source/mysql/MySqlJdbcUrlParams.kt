/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mysql

import com.mysql.cj.conf.PropertyKey
import io.airbyte.cdk.ConfigErrorException

/**
 * Driver properties that the JDBC URL Params field does not accept: they make the driver read a
 * file or a URL of its own machine, or load a class by name. The connector needs none of them to
 * read from MySQL.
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
        PropertyKey.logger,
        PropertyKey.profilerEventHandler,
        PropertyKey.propertiesTransform,
        PropertyKey.queryInfoCacheFactory,
        PropertyKey.queryInterceptors,
        PropertyKey.serverConfigCacheFactory,
        PropertyKey.socketFactory,
    )

/**
 * Rejects a JDBC URL param that the connector does not pass to the driver.
 *
 * The name is resolved with the driver's own lookup, so an alias of a rejected property is rejected
 * too, and the check follows the driver's rule for letter case.
 */
internal fun requireSupportedJdbcUrlParam(name: String) {
    // fromValue comes from Java and returns null for a name the driver does not know.
    val property: PropertyKey? = PropertyKey.fromValue(name)
    if (property in rejectedProperties) {
        throw ConfigErrorException(
            "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
        )
    }
}
