/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.bigquery

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.google.auth.oauth2.ServiceAccountCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.util.Jsons
import java.io.IOException
import java.net.URI
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

internal const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"

/**
 * Loads a service account key with Google's fixed token endpoint and universe.
 *
 * - Requires type `service_account`.
 * - Accepts only an omitted token endpoint or one of Google's two token endpoints.
 * - Accepts only an omitted, Java-trim-empty, or `googleapis.com` universe domain.
 *
 * Parser failures omit their causes because they can include key contents.
 */
internal fun serviceAccountCredentials(credentialsJson: String): ServiceAccountCredentials {
    val node: JsonNode =
        try {
            Jsons.reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(credentialsJson.toByteArray())
        } catch (_: Exception) {
            throw ConfigErrorException("'credentials_json' is not valid JSON.")
        }
    if (!node.isObject) {
        throw ConfigErrorException("'credentials_json' must be a JSON object.")
    }
    if (node.get("type")?.isTextual != true || node.get("type").asText() != "service_account") {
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
    validatePrivateKey(required("private_key"))
    required("client_email")
    return try {
        ServiceAccountCredentials.fromStream(Jsons.writeValueAsBytes(node).inputStream())
            .toBuilder()
            .setTokenServerUri(URI.create(GOOGLE_TOKEN_ENDPOINT))
            .setUniverseDomain("googleapis.com")
            .build()
    } catch (_: IOException) {
        throw ConfigErrorException("Unable to parse 'credentials_json' as a service account key.")
    } catch (_: IllegalArgumentException) {
        throw ConfigErrorException("Unable to parse 'credentials_json' as a service account key.")
    } catch (_: ClassCastException) {
        throw ConfigErrorException("Unable to parse 'credentials_json' as a service account key.")
    }
}

private fun validatePrivateKey(privateKeyPem: String) {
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
