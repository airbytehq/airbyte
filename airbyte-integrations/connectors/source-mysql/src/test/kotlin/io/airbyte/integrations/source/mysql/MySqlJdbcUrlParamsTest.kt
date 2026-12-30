/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mysql

import io.airbyte.cdk.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MySqlJdbcUrlParamsTest {
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "allowLoadLocalInfile",
                "allowLoadLocalInfileInPath",
                "allowUrlInLocalInfile",
                "clientCertificateKeyStoreUrl",
                "trustCertificateKeyStoreUrl",
                "idTokenFile",
                "ociConfigFile",
                "serverRSAPublicKeyFile",
                "xdevapi.ssl-keystore",
                "xdevapiSslKeystore",
                "xdevapi.ssl-truststore",
                "xdevapiSslTruststore",
                "xdevapi.compression-extensions",
                "xdevapiCompressionExtensions",
                "protocol",
                "PROTOCOL",
                "path",
                "PATH",
                "namedPipePath",
                "useConfigs",
                // Names that Debezium reads as binlog client SSL properties.
                "ssl.mode",
                "ssl.truststore",
                "ssl.truststore.password",
                "ssl.keystore",
                "ssl.keystore.password",
                // Classes that Debezium loads by name.
                "jdbc.driver",
                "connection.factory.class",
                // Classes that the driver loads by name.
                "authenticationPlugins",
                "defaultAuthenticationPlugin",
                "authenticationOpenidConnectCallbackHandler",
                "authenticationWebAuthnCallbackHandler",
                "clientInfoProvider",
                "connectionLifecycleInterceptors",
                "exceptionInterceptors",
                "ha.loadBalanceStrategy",
                "loadBalanceExceptionChecker",
                "loadBalanceSQLExceptionSubclassFailover",
                "logger",
                "profilerEventHandler",
                "propertiesTransform",
                "queryInfoCacheFactory",
                "queryInterceptors",
                "serverConfigCacheFactory",
                "socketFactory",
                // Aliases of a rejected property.
                "haLoadBalanceStrategy",
                "parseInfoCacheFactory",
            ],
    )
    fun `a restricted parameter is rejected`(name: String) {
        val e = assertThrows<ConfigErrorException> { rejectRestrictedJdbcUrlParam(name) }

        assertEquals(
            "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
            e.message,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "connectTimeout",
                "socketTimeout",
                "sessionVariables",
                "useCursorFetch",
                "tinyInt1isBit",
                "zeroDateTimeBehavior",
                "characterEncoding",
                "sslMode",
                "notADriverProperty",
                // The driver does not know these names in another letter case and ignores them.
                "ALLOWLOADLOCALINFILE",
                "socketfactory",
                "",
            ],
    )
    fun `other parameters are accepted`(name: String) {
        assertDoesNotThrow { rejectRestrictedJdbcUrlParam(name) }
    }
}
