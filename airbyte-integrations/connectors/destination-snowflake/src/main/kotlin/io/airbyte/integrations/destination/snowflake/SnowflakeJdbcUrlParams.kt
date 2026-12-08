/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Parses the `JDBC URL Params` option, builds the JDBC URL query from it and, on Airbyte Cloud,
 * checks each parameter name.
 *
 * The Snowflake JDBC driver reads a name in one of two ways. A name in its connection property list
 * configures the driver itself. Any other name is sent to Snowflake as a session parameter, for
 * example `TIMEZONE` or `QUERY_TAG`.
 *
 * ```
 * name is a driver connection property? --no--> accepted (session parameter)
 *        |
 *       yes
 *        |
 * name is in ALLOWED_DRIVER_PROPERTIES? --yes--> accepted
 *        |
 *        no
 *        |
 * name is `authenticator` with a value in ALLOWED_AUTHENTICATORS? --yes--> accepted
 *        |
 *        no --> rejected
 * ```
 */
object SnowflakeJdbcUrlParams {
    private val log = KotlinLogging.logger {}

    private val PAIR = "^([^=]+)=(.*)$".toRegex()

    /**
     * Gives a name the form in which the driver compares it. The driver changes each name to upper
     * case with `Locale.US` and then looks it up in lower case, so letters such as the dotless `ı`
     * become plain ASCII letters.
     */
    internal fun normalize(name: String): String =
        name.trim().uppercase(Locale.US).lowercase(Locale.US)

    /**
     * Driver connection properties that only tune timeouts, retries, formats or metadata search.
     */
    internal val ALLOWED_DRIVER_PROPERTIES: Set<String> =
        setOf(
                "application",
                "loginTimeout",
                "networkTimeout",
                "queryTimeout",
                "retryTimeout",
                "maxHttpRetries",
                "HTTP_CLIENT_CONNECTION_TIMEOUT",
                "HTTP_CLIENT_SOCKET_TIMEOUT",
                "passcode",
                "passcodeInPassword",
                // Certificate revocation checks and host name syntax of the connection itself.
                "insecureMode",
                "disableOCSPChecks",
                "ocspFailOpen",
                "allowUnderscoresInHost",
                "validateDefaultParameters",
                "stringsQuotedForColumnDef",
                "enablePatternSearch",
                "ENABLE_EXACT_SCHEMA_SEARCH_ENABLED",
                "ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS",
                "JDBC_ARROW_TREAT_DECIMAL_AS_INT",
                "JDBC_DEFAULT_FORMAT_DATE_WITH_TIMEZONE",
                "JDBC_GET_DATE_USE_NULL_TIMEZONE",
                "CLIENT_TREAT_TIME_AS_WALL_CLOCK_TIME",
                "IMPLICIT_SERVER_SIDE_QUERY_TIMEOUT",
                "CLEAR_BATCH_ONLY_AFTER_SUCCESSFUL_EXECUTION",
                "disableQueryContextCache",
                "gzipDisabled",
                // The connector sets these as data source properties, and the driver uses a data
                // source property in place of a URL parameter with the same name.
                "user",
                "password",
                "db",
                "database",
                "warehouse",
                "schema",
                "role",
            )
            .map { normalize(it) }
            .toSet()

    /** Every other name that the pinned driver reads as a connection property or URL switch. */
    internal val REJECTED_DRIVER_PROPERTIES: Set<String> =
        setOf(
                "serverURL",
                "account",
                "ssl",
                "token",
                "id_token_password",
                "authenticator",
                "oktausername",
                "privateKey",
                "private_key_file",
                "private_key_base64",
                "private_key_file_pwd",
                "private_key_pwd",
                "oauthRedirectUri",
                "oauthClientID",
                "oauthClientSecret",
                "oauthScope",
                "oauthAuthorizationUrl",
                "oauthTokenRequestUrl",
                "oauthEnableSingleUseRefreshTokens",
                "workloadIdentityProvider",
                "workloadIdentityEntraResource",
                "workloadIdentityImpersonationPath",
                "workloadIdentityAwsExternalId",
                "workloadIdentityAwsUseOutboundToken",
                "workloadIdentityHost",
                "workload_identity_host",
                "useProxy",
                "proxyHost",
                "proxyPort",
                "proxyUser",
                "proxyPassword",
                "nonProxyHosts",
                "proxyProtocol",
                "disableSocksProxy",
                "tracing",
                "client_config_file",
                "ENABLE_DIAGNOSTICS",
                "DIAGNOSTICS_ALLOWLIST_FILE",
                "JAVA_LOGGING_CONSOLE_STD_OUT",
                "JAVA_LOGGING_CONSOLE_STD_OUT_THRESHOLD",
                "net.snowflake.client.jdbc.HttpHeadersCustomizer",
                "MIN_TLS_VERSION",
                "MAX_TLS_VERSION",
                "CERT_REVOCATION_CHECK_MODE",
                "ALLOW_CERTIFICATES_WITHOUT_CRL_URL",
                "disableSamlURLCheck",
                "disableConsoleLogin",
                "BROWSER_RESPONSE_TIMEOUT",
                "clientStoreTemporaryCredential",
                "clientRequestMfaToken",
                // The driver also reads these two switches under their session parameter names.
                "CLIENT_STORE_TEMPORARY_CREDENTIAL",
                "CLIENT_REQUEST_MFA_TOKEN",
                "disableGcsDefaultCredentials",
                "disablePlatformDetection",
                "platformDetectionTimeoutMs",
                "enablePutGet",
                "enableCopyResultSet",
                "putGetMaxRetries",
                "ownerOnlyStageFilePermissionsEnabled",
                "appId",
                "appVersion",
                "snowflakeClientInfo",
                "user_agent_suffix",
                "CLIENT_OUT_OF_BAND_TELEMETRY_ENABLED",
                "htapOOBTelemetryEnabled",
                "injectSocketTimeout",
                "injectClientPause",
                "inject_wait_in_put",
            )
            .map { normalize(it) }
            .toSet()

    /** Sign-in methods that use only the Snowflake host of the connection. */
    internal val ALLOWED_AUTHENTICATORS: Set<String> =
        setOf(
            "snowflake",
            "snowflake_jwt",
            "username_password_mfa",
            "programmatic_access_token",
        )

    const val UNSUPPORTED_AUTHENTICATOR_MESSAGE: String =
        "JDBC URL Params: this value of the parameter 'authenticator' is not supported on " +
            "Airbyte Cloud. Select the sign-in method in the Authorization Method option."

    const val INVALID_ENCODING_MESSAGE: String =
        "JDBC URL Params: a name or a value has an invalid percent-encoding. Write a literal % as %25."

    fun unsupportedParameterMessage(lowercaseName: String): String =
        "JDBC URL Params: the parameter '$lowercaseName' is not supported on Airbyte Cloud. " +
            "Remove it from the JDBC URL Params option."

    /**
     * Splits the option on `&` into URL-decoded name and value pairs, as the driver reads a URL
     * query. Ignores pairs without `=`.
     */
    fun parse(raw: String?): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        for (pair in (raw ?: "").trim().split("&")) {
            if (pair.isBlank()) {
                continue
            }
            val result: MatchResult? = PAIR.matchEntire(pair)
            if (result == null) {
                log.warn { "Ignoring a JDBC URL param that is not a name=value pair." }
                continue
            }
            val (key: String, value: String) =
                try {
                    decode(result.groupValues[1]) to decode(result.groupValues[2])
                } catch (e: IllegalArgumentException) {
                    throw ConfigErrorException(INVALID_ENCODING_MESSAGE)
                }
            pairs.add(key to value)
        }
        return pairs
    }

    private fun decode(urlEncoded: String): String =
        URLDecoder.decode(urlEncoded.trim(), StandardCharsets.UTF_8)

    /** Builds the query part of the JDBC URL, with each name and value URL-encoded. */
    fun toQuery(pairs: List<Pair<String, String>>): String =
        pairs.joinToString("&") { (name, value) ->
            URLEncoder.encode(name, StandardCharsets.UTF_8) +
                "=" +
                URLEncoder.encode(value, StandardCharsets.UTF_8)
        }

    /** True when the host would add its own query or fragment to the JDBC URL. */
    fun hostAddsUrlParts(host: String): Boolean = host.contains('?') || host.contains('#')

    const val HOST_SYNTAX_MESSAGE: String =
        "Host: enter the account host name only, without a query string or a fragment."

    /**
     * Rejects, with a config error, the first pair whose name is a driver connection property that
     * Airbyte Cloud does not support. The message names the property from the connector's own list
     * and never contains the value.
     */
    fun validateForCloud(pairs: List<Pair<String, String>>) {
        for ((name, value) in pairs) {
            val lowercaseName: String = normalize(name)
            if (lowercaseName == "authenticator") {
                if (value.trim().lowercase(Locale.US) !in ALLOWED_AUTHENTICATORS) {
                    throw ConfigErrorException(UNSUPPORTED_AUTHENTICATOR_MESSAGE)
                }
                continue
            }
            if (lowercaseName in REJECTED_DRIVER_PROPERTIES) {
                throw ConfigErrorException(unsupportedParameterMessage(lowercaseName))
            }
        }
    }
}
