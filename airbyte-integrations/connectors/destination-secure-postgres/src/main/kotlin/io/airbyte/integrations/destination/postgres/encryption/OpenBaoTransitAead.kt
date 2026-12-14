/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.crypto.tink.Aead
import io.airbyte.cdk.ConfigErrorException
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.security.GeneralSecurityException
import java.time.Duration
import java.util.Base64

/**
 * Failure of an OpenBao Transit call. Carries only a status-style [code]; never the response body,
 * address, token or any cause, so it is safe to surface in logs.
 */
class OpenBaoException(val code: String) :
    GeneralSecurityException("OpenBao Transit request failed")

/** Where the connector reaches the OpenBao Proxy. Deployment config, never profile or user data. */
internal object OpenBaoAddress {
    const val ADDRESS_ENV = "AIRBYTE_OPENBAO_ADDR"
    const val ALLOW_INSECURE_ENV = "AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP"

    /**
     * `https` always; `http` only when [ALLOW_INSECURE_ENV] is `true` and the host stays inside the
     * cluster (loopback, `*.svc`, `*.svc.cluster.local`). The Proxy and the connector exchange
     * cleartext keysets, so a mistyped LAN address must not be accepted over plain HTTP.
     */
    fun parse(env: (String) -> String?): URI {
        val raw = env(ADDRESS_ENV)
        requireConfig(!raw.isNullOrBlank(), "Missing $ADDRESS_ENV")
        val uri =
            try {
                URI(raw!!.trim())
            } catch (_: URISyntaxException) {
                throw invalid()
            }
        val host = uri.host?.lowercase()
        val scheme = uri.scheme?.lowercase()
        val plainPath = uri.rawPath.isNullOrEmpty() || uri.rawPath == "/"
        if (
            host.isNullOrEmpty() ||
                (scheme != "https" && scheme != "http") ||
                uri.rawUserInfo != null ||
                uri.rawQuery != null ||
                uri.rawFragment != null ||
                !plainPath ||
                uri.port == 0 ||
                uri.port > 65535
        ) {
            throw invalid()
        }
        if (scheme == "http") {
            requireConfig(env(ALLOW_INSECURE_ENV) == "true", "Invalid OpenBao address")
            requireConfig(isClusterLocal(host), "Invalid OpenBao address")
        }
        val port = if (uri.port == -1) "" else ":${uri.port}"
        return URI("$scheme://$host$port")
    }

    private fun isClusterLocal(host: String) =
        host == "localhost" ||
            host == "127.0.0.1" ||
            host == "[::1]" ||
            host.endsWith(".svc") ||
            host.endsWith(".svc.cluster.local")

    private fun invalid() = ConfigErrorException("Invalid OpenBao address")
}

/**
 * Minimal Transit client for the OpenBao Proxy. It sends no token: the Proxy holds the AppRole
 * identity. `X-Vault-Request: true` is the Proxy listener's required header (SSRF guard, not
 * authentication). Retry budget mirrors the Google KMS client: transient statuses only, 3 attempts,
 * 3s per request, 10s overall.
 */
class OpenBaoTransitClient
internal constructor(
    private val base: URI,
    private val http: HttpClient = newHttpClient(),
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleeper: (Long) -> Unit = Thread::sleep,
) : AutoCloseable {
    private val mapper = ObjectMapper()

    fun encrypt(mount: String, key: String, plaintext: ByteArray, associatedData: ByteArray): String {
        val body = linkedMapOf<String, String>("plaintext" to b64(plaintext))
        if (associatedData.isNotEmpty()) body["associated_data"] = b64(associatedData)
        val ciphertext = call("encrypt", mount, key, body, "ciphertext")
        if (ciphertext.length > MAX_CIPHERTEXT_CHARS || !CIPHERTEXT.matches(ciphertext)) {
            throw OpenBaoException(CRYPTO_FAILURE)
        }
        return ciphertext
    }

    fun decrypt(mount: String, key: String, ciphertext: String, associatedData: ByteArray): ByteArray {
        if (ciphertext.length > MAX_CIPHERTEXT_CHARS || !CIPHERTEXT.matches(ciphertext)) {
            throw OpenBaoException(CRYPTO_FAILURE)
        }
        val body = linkedMapOf<String, String>("ciphertext" to ciphertext)
        if (associatedData.isNotEmpty()) body["associated_data"] = b64(associatedData)
        val plaintext = call("decrypt", mount, key, body, "plaintext")
        return try {
            Base64.getDecoder().decode(plaintext)
        } catch (_: IllegalArgumentException) {
            throw OpenBaoException(CRYPTO_FAILURE)
        }
    }

    private fun call(
        operation: String,
        mount: String,
        key: String,
        body: Map<String, String>,
        field: String,
    ): String {
        if (!NAME.matches(mount) || !NAME.matches(key)) throw OpenBaoException(CRYPTO_FAILURE)
        val payload = mapper.writeValueAsBytes(body)
        val uri = URI("$base/v1/$mount/$operation/$key")
        val deadline = nanoTime() + TOTAL_BUDGET.toNanos()
        var attempt = 0
        while (true) {
            val remaining = Duration.ofNanos(deadline - nanoTime())
            if (remaining.isZero || remaining.isNegative) throw OpenBaoException(DEADLINE_EXCEEDED)
            val code =
                try {
                    return parse(send(uri, payload, minOf(REQUEST_TIMEOUT, remaining)), field)
                } catch (e: OpenBaoRetryable) {
                    e.code
                }
            attempt++
            if (attempt >= MAX_ATTEMPTS) throw OpenBaoException(code)
            val pause = minOf(BACKOFF_START shl (attempt - 1), BACKOFF_MAX)
            val left = Duration.ofNanos(deadline - nanoTime()).toMillis()
            if (left <= 0) throw OpenBaoException(DEADLINE_EXCEEDED)
            try {
                sleeper(minOf(pause, left))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
        }
    }

    private fun send(uri: URI, payload: ByteArray, timeout: Duration): ByteArray {
        val request =
            HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .version(HttpClient.Version.HTTP_1_1)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("X-Vault-Request", "true")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build()
        val response =
            try {
                http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            } catch (_: HttpTimeoutException) {
                throw OpenBaoRetryable(DEADLINE_EXCEEDED)
            } catch (_: IOException) {
                throw OpenBaoRetryable(UNAVAILABLE)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
        response.body().use { stream ->
            val status = response.statusCode()
            if (status != 200) {
                throw when (status) {
                    400 -> OpenBaoException("INVALID_ARGUMENT")
                    403 -> OpenBaoException("PERMISSION_DENIED")
                    404 -> OpenBaoException("NOT_FOUND")
                    412 -> OpenBaoException("FAILED_PRECONDITION")
                    429 -> OpenBaoRetryable("RESOURCE_EXHAUSTED")
                    500 -> OpenBaoException("INTERNAL")
                    502,
                    503,
                    504 -> OpenBaoRetryable(UNAVAILABLE)
                    else -> OpenBaoException(CRYPTO_FAILURE)
                }
            }
            val bytes = stream.readNBytes(MAX_BODY_BYTES + 1)
            if (bytes.size > MAX_BODY_BYTES) throw OpenBaoException(CRYPTO_FAILURE)
            return bytes
        }
    }

    private fun parse(bytes: ByteArray, field: String): String {
        val value =
            try {
                mapper.readTree(bytes)?.path("data")?.path(field)
            } catch (_: IOException) {
                null
            }
        if (value == null || !value.isTextual) throw OpenBaoException(CRYPTO_FAILURE)
        return value.textValue()
    }

    override fun close() = http.close()

    /** Internal marker: the call may be retried within the budget. */
    private class OpenBaoRetryable(val code: String) : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    companion object {
        const val CRYPTO_FAILURE = "CRYPTO_FAILURE"
        const val UNAVAILABLE = "UNAVAILABLE"
        const val DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED"
        private const val MAX_ATTEMPTS = 3
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_CIPHERTEXT_CHARS = 16 * 1024
        private const val BACKOFF_START = 200L
        private const val BACKOFF_MAX = 1000L
        private val REQUEST_TIMEOUT = Duration.ofSeconds(3)
        private val TOTAL_BUDGET = Duration.ofSeconds(10)
        private val NAME = Regex("[A-Za-z0-9_-]+")
        private val CIPHERTEXT = Regex("vault:v[1-9][0-9]*:[A-Za-z0-9+/]+=*")

        private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

        fun newHttpClient(): HttpClient =
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(REQUEST_TIMEOUT)
                .build()
    }
}

/**
 * Tink [Aead] backed by an OpenBao Transit key (`aes256-gcm96`, not derived). Tink's own HashiCorp
 * integration is unusable here: it sends AAD as `context`, which only applies to derived keys.
 *
 * The wrapped keyset is the UTF-8 bytes of Transit's `vault:vN:...` string, kept as opaque bytes.
 * A writer only calls [encrypt]; [decrypt] exists for tests and diagnostic tools.
 */
class OpenBaoTransitAead(
    private val client: OpenBaoTransitClient,
    private val mount: String,
    private val key: String,
) : Aead {
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        client.encrypt(mount, key, plaintext, associatedData).toByteArray(Charsets.UTF_8)

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray =
        client.decrypt(mount, key, String(ciphertext, Charsets.UTF_8), associatedData)
}
