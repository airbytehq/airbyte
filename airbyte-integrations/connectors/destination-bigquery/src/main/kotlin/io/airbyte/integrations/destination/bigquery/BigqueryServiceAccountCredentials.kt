/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery

import com.fasterxml.jackson.databind.DeserializationFeature
import com.google.auth.oauth2.ServiceAccountCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.util.Jsons
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

private const val SERVICE_ACCOUNT_TYPE = "service_account"

internal const val NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE =
    "The Service Account Key JSON must be a Google Cloud service account key: a JSON object " +
        "with \"type\": \"$SERVICE_ACCOUNT_TYPE\". Other credential types are not supported."

internal const val INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE =
    "The Service Account Key JSON is not a complete service account key. Paste the whole key " +
        "file that Google Cloud created, with its client_id, client_email, private_key and " +
        "private_key_id fields."

private val singleValueReader = Jsons.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

/**
 * Builds the credentials for the service account key in [credentialsJson].
 *
 * - Rejects text that is not exactly one JSON object.
 * - Rejects a `type` that is missing or is not `service_account`.
 * - Rejects a service account key that the Google auth library cannot read.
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
            throw ConfigErrorException(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE)
        }

    val type = key?.get("type")?.takeIf { it.isTextual }?.asText()
    if (type != SERVICE_ACCOUNT_TYPE) {
        throw ConfigErrorException(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE)
    }

    return try {
        ServiceAccountCredentials.fromStream(ByteArrayInputStream(keyBytes))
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
