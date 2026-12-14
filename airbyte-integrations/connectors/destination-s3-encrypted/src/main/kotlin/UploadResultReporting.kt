/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import com.fasterxml.jackson.annotation.JsonProperty
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import io.airbyte.integrations.destination.s3_encrypted.encryption.requireSafe
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

data class UploadResultReporting(
    val enabled: Boolean = false,
    @get:JsonProperty("api_base_url") val apiBaseUrl: String = "",
    @get:JsonProperty("auth_token")
    @get:JsonSchemaInject(json = """{"airbyte_secret":true}""")
    val authToken: String = "",
    @get:JsonProperty("request_timeout_seconds") val timeoutSeconds: Int = 10,
    @get:JsonProperty("max_attempts") val maxAttempts: Int = 3,
) {
    fun validate() {
        requireSafe(
            timeoutSeconds in 1..60 && maxAttempts in 1..5,
            "Invalid upload reporting limits",
        )
        if (!enabled) return
        val uri =
            try {
                URI(apiBaseUrl)
            } catch (_: Exception) {
                throw io.airbyte.cdk.ConfigErrorException("Invalid reporting URL")
            }
        requireSafe(
            (uri.scheme == "https" || uri.scheme == "http") &&
                uri.host != null &&
                uri.userInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null &&
                authToken.isNotBlank() &&
                !authToken.contains('\n') &&
                !authToken.contains('\r'),
            "Upload reporting requires an http(s) URL and credential",
        )
    }
}

internal suspend fun reportUpload(
    config: UploadResultReporting,
    rowId: String,
    token: String,
    uri: String,
) {
    if (!config.enabled) return
    val client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(config.timeoutSeconds.toLong()))
            .build()
    try {
        val body =
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .writeValueAsString(mapOf("processing_token" to token, "s3_uri" to uri))
        val request =
            HttpRequest.newBuilder(
                    URI(
                        config.apiBaseUrl.trimEnd('/') +
                            "/internal/attachments/" +
                            rowId +
                            "/upload-result"
                    )
                )
                .timeout(Duration.ofSeconds(config.timeoutSeconds.toLong()))
                .header("Authorization", "Bearer " + config.authToken)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build()
        repeat(config.maxAttempts) { attempt ->
            val status =
                try {
                    runInterruptible(Dispatchers.IO) {
                        client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
                    }
                } catch (_: java.io.IOException) {
                    503
                }
            if (status == 200) return
            requireSafe(status == 429 || status >= 500, "Upload reporting rejected")
            if (attempt + 1 < config.maxAttempts) delay(200L shl attempt)
        }
        throw io.airbyte.cdk.ConfigErrorException("Upload reporting exhausted retries")
    } finally {
        client.close()
    }
}
