/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery

import com.fasterxml.jackson.core.JsonProcessingException
import com.google.auth.oauth2.ServiceAccountCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.util.Jsons
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

private const val SERVICE_ACCOUNT_TYPE = "service_account"

internal const val NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE =
    "The Service Account Key JSON must be a Google Cloud service account key: a JSON object " +
        "with \"type\": \"$SERVICE_ACCOUNT_TYPE\". Other credential types are not supported."

/**
 * Builds the credentials for the service account key in [credentialsJson].
 *
 * - Rejects text that is not a JSON object.
 * - Rejects a `type` that is missing or is not `service_account`.
 *
 * The `type` is read here, before any credential object exists, so the accepted types do not depend
 * on the Google auth library.
 */
internal fun serviceAccountCredentials(credentialsJson: String): ServiceAccountCredentials {
    val key =
        try {
            Jsons.readTree(credentialsJson)
        } catch (_: JsonProcessingException) {
            // The parser message can quote the key, so it is not attached.
            throw ConfigErrorException(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE)
        }

    val type = key?.get("type")?.takeIf { it.isTextual }?.asText()
    if (type != SERVICE_ACCOUNT_TYPE) {
        throw ConfigErrorException(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE)
    }

    return ServiceAccountCredentials.fromStream(
        ByteArrayInputStream(credentialsJson.toByteArray(StandardCharsets.UTF_8)),
    )
}
