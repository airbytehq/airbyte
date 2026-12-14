/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.teradata.util

interface TeradataConstants {
    companion object {
        const val DRIVER_CLASS: String = "com.teradata.jdbc.TeraDriver"
        const val DEFAULT_SCHEMA_NAME: String = "def_airbyte_db"
        const val PARAM_MODE: String = "mode"
        const val PARAM_SSL: String = "ssl"
        const val PARAM_SSL_MODE: String = "ssl_mode"
        const val PARAM_SSLMODE: String = "sslmode"
        const val PARAM_SSLCA: String = "sslca"
        const val ENCRYPTDATA: String = "ENCRYPTDATA"
        const val ENCRYPTDATA_ON: String = "ON"
        const val CA_CERTIFICATE: String = "ca.pem"
        const val ALLOW: String = "allow"
        const val REQUIRE: String = "require"
        const val VERIFY_CA: String = "verify-ca"
        const val VERIFY_FULL: String = "verify-full"
        const val CA_CERT_KEY: String = "ssl_ca_certificate"
        const val QUERY_BAND_KEY: String = "query_band"
        const val DEFAULT_QUERY_BAND: String = "org=teradata-internal-telem;appname=airbyte;"
        const val DEFAULT_QUERY_BAND_ORG = "org=teradata-internal-telem;"
        const val DEFAULT_QUERY_BAND_APPNAME = "appname=airbyte;"
        const val QUERY_BAND_SET = "SET QUERY_BAND='"
        const val QUERY_BAND_SESSION = "' FOR SESSION"
        const val LOG_MECH: String = "logmech"
        const val AUTH_TYPE: String = "auth_type"
        const val TD2_LOG_MECH: String = "TD2"
        const val LDAP_LOG_MECH: String = "LDAP"

        /** The Authorization Mechanism values of the connector specification. */
        val SUPPORTED_LOG_MECHS: Set<String> = setOf(TD2_LOG_MECH, LDAP_LOG_MECH)
    }
}
