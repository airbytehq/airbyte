/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.google.auth.oauth2.ServiceAccountCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.util.Jsons
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets

private const val SERVICE_ACCOUNT_TYPE = "service_account"

internal const val INVALID_SERVICE_ACCOUNT_KEY_JSON_MESSAGE =
    "The Service Account Key JSON is not valid JSON. " +
        "Paste a single valid JSON object from the service account key file that Google Cloud created."

internal const val NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE =
    "The Service Account Key JSON must be a Google Cloud service account key: a JSON object " +
        "with \"type\": \"$SERVICE_ACCOUNT_TYPE\". Other credential types are not supported."

internal const val INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE =
    "The Service Account Key JSON is not a complete service account key. Paste the whole key " +
        "file that Google Cloud created, with its client_id, client_email, private_key and " +
        "private_key_id fields."

internal const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"

/** The `token_uri` values of keys that Google Cloud creates; older keys hold the second one. */
private val acceptedTokenUris =
    setOf(GOOGLE_TOKEN_ENDPOINT, "https://accounts.google.com/o/oauth2/token")

private val acceptedUniverseDomains = setOf("googleapis.com")

private val singleValueReader = Jsons.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

/**
 * Builds the credentials for the service account key in [credentialsJson].
 *
 * - Rejects text that is not exactly one JSON object.
 * - Rejects a `type` that is missing or is not `service_account`.
 * - Rejects a `token_uri` that is not one of Google's token endpoints.
 * - Rejects a `universe_domain` that is not `googleapis.com`. A blank value counts as absent: the
 *   Google auth library uses `googleapis.com` for it.
 * - Rejects a service account key that the Google auth library cannot read.
 *
 * `token_uri` and `universe_domain` are the two key fields from which the Google auth library
 * builds request addresses. The credentials always request tokens from [GOOGLE_TOKEN_ENDPOINT],
 * whichever accepted `token_uri` the key holds.
 *
 * The `type` is read here, before any credential object exists, so the accepted types do not depend
 * on the Google auth library.
 */
internal fun serviceAccountCredentials(credentialsJson: String): ServiceAccountCredentials {
    // Both readers get the same bytes, so they detect the encoding and a byte-order mark alike.
    val keyBytes = credentialsJson.toByteArray(StandardCharsets.UTF_8)

    val key =
        try {
            singleValueReader.readTree(keyBytes)
        } catch (_: IOException) {
            // The parser message can quote the key, so it is not attached.
            throw ConfigErrorException(INVALID_SERVICE_ACCOUNT_KEY_JSON_MESSAGE)
        }

    if (key == null || key.isMissingNode) {
        throw ConfigErrorException(INVALID_SERVICE_ACCOUNT_KEY_JSON_MESSAGE)
    }

    val type = key.get("type")?.takeIf { it.isTextual }?.asText()
    if (type != SERVICE_ACCOUNT_TYPE) {
        throw ConfigErrorException(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE)
    }

    if (
        !key.isAbsentOrOneOf("token_uri", acceptedTokenUris) ||
            !key.isAbsentOrOneOf("universe_domain", acceptedUniverseDomains, blankIsAbsent = true)
    ) {
        throw ConfigErrorException(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE)
    }

    return try {
        ServiceAccountCredentials.fromStream(ByteArrayInputStream(keyBytes))
            .toBuilder()
            .setTokenServerUri(URI.create(GOOGLE_TOKEN_ENDPOINT))
            .build()
    } catch (_: IOException) {
        // The stream is in memory, so this can only be a key the library cannot read.
        throw ConfigErrorException(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE)
    } catch (_: ClassCastException) {
        // A field that holds a value of another JSON type.
        throw ConfigErrorException(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE)
    } catch (_: IllegalArgumentException) {
        // A field value that the library refuses, such as a private key it cannot decode.
        throw ConfigErrorException(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE)
    }
}

/**
 * True when [field] is missing or JSON null, or is a string in [accepted]. With [blankIsAbsent], a
 * blank string also counts as missing.
 */
private fun JsonNode.isAbsentOrOneOf(
    field: String,
    accepted: Set<String>,
    blankIsAbsent: Boolean = false,
): Boolean {
    // get comes from Java and returns null for a missing field.
    val value: JsonNode? = get(field)
    if (value == null || value.isNull) {
        return true
    }
    if (!value.isTextual) {
        return false
    }
    return value.asText() in accepted || (blankIsAbsent && value.asText().isBlankForGoogleAuth())
}

/**
 * True when the Google auth library reads this value as blank: it is empty after Java's
 * `String.trim`, which removes only the characters up to U+0020. Kotlin's `isBlank` also accepts
 * other Unicode whitespace, which the library keeps as part of the value.
 */
private fun String.isBlankForGoogleAuth(): Boolean = all { it <= ' ' }
