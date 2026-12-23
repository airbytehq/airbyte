/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.fusion

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.OAuth2CredentialsWithRefresh
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Date

class FusionGcsCredentials
internal constructor(
    private val tokenFile: Path,
    private val bucket: String,
    private val objectPrefix: String,
    private val clock: Clock,
    private val sleep: (Duration) -> Unit,
) {
    constructor(
        tokenFile: Path,
        bucket: String,
        objectPrefix: String,
    ) : this(tokenFile, bucket, objectPrefix, Clock.systemUTC(), ::sleepFor)

    sealed interface StartupResult

    class Disabled(val reason: String) : StartupResult

    class Token
    internal constructor(
        private val accessToken: String,
        val expiresAt: Instant,
        val bucket: String,
        val objectPrefix: String,
    ) : StartupResult {
        internal fun asAccessToken() = AccessToken(accessToken, Date.from(expiresAt))

        override fun toString(): String =
            "Fusion GCS token (access_token=[redacted], expires_at=$expiresAt)"
    }

    /** Use one instance per uploader; explicitly refresh it once when GCS rejects a token. */
    fun credentials(): OAuth2CredentialsWithRefresh =
        MaskedCredentials(
            OAuth2CredentialsWithRefresh.newBuilder().setRefreshHandler(::readUsableToken).apply {
                setRefreshMargin(Duration.ofMinutes(5))
                setExpirationMargin(MINIMUM_REMAINING)
            },
        )

    internal fun readUsableToken(): AccessToken {
        val first = readScopedToken()
        val deadline = first.expiresAt.plus(Duration.ofMinutes(10))
        var token = first
        while (true) {
            val now = clock.instant()
            if (Duration.between(now, token.expiresAt) > MINIMUM_REMAINING) {
                return token.asAccessToken()
            }
            if (!now.isBefore(deadline)) {
                throw FusionTokenException(
                    "Fusion GCS token at $tokenFile expired at ${first.expiresAt} and was not refreshed",
                )
            }
            sleep(minOf(Duration.ofSeconds(5), Duration.between(now, deadline)))
            token = readScopedToken()
        }
    }

    internal fun checkTokenFile() {
        readScopedToken()
    }

    private fun readScopedToken(): Token {
        val token =
            try {
                readFile(tokenFile)
            } catch (_: NoSuchFileException) {
                throw FusionTokenException("Fusion GCS token file not found at $tokenFile")
            }
        return when (token) {
            is Disabled -> throw FusionUploadDisabledException(token.reason)
            is Token -> {
                if (token.bucket != bucket || token.objectPrefix != objectPrefix) {
                    throw FusionTokenException("Fusion GCS token scope changed at $tokenFile")
                }
                token
            }
        }
    }

    private class MaskedCredentials(builder: Builder) : OAuth2CredentialsWithRefresh(builder) {
        override fun toString(): String = "Fusion GCS credentials (access_token=[redacted])"
    }

    companion object {
        private val reader =
            ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        private val MINIMUM_REMAINING = Duration.ofSeconds(60)

        @JvmStatic
        fun readAtStartup(tokenFile: Path): StartupResult =
            readAtStartup(tokenFile, Clock.systemUTC(), ::sleepFor)

        internal fun readAtStartup(
            tokenFile: Path,
            clock: Clock,
            sleep: (Duration) -> Unit,
        ): StartupResult {
            val deadline = clock.instant().plus(Duration.ofMinutes(5))
            while (true) {
                try {
                    return readFile(tokenFile)
                } catch (_: NoSuchFileException) {
                    val remaining = Duration.between(clock.instant(), deadline)
                    if (remaining <= Duration.ZERO) {
                        throw FusionTokenException("Fusion GCS token file not found at $tokenFile")
                    }
                    sleep(minOf(Duration.ofSeconds(2), remaining))
                }
            }
        }

        private fun readFile(tokenFile: Path): StartupResult {
            fun malformed(field: String? = null): Nothing {
                val detail = field?.let { ": invalid $it" }.orEmpty()
                throw FusionTokenException("Malformed Fusion GCS token file at $tokenFile$detail")
            }
            val json: JsonNode =
                try {
                    Files.newInputStream(tokenFile).use { reader.readTree(it) }
                } catch (e: NoSuchFileException) {
                    throw e
                } catch (_: JsonProcessingException) {
                    malformed()
                } catch (_: IOException) {
                    throw FusionTokenException("Could not read Fusion GCS token file at $tokenFile")
                }
            if (!json.isObject) malformed()
            fun field(name: String): String =
                json.path(name).takeIf { it.isTextual }?.textValue()?.takeIf { it.isNotBlank() }
                    ?: malformed(name)
            if (json.path("disabled").booleanValue()) return Disabled(field("reason"))
            val expiresAt =
                try {
                    Instant.parse(field("expires_at"))
                } catch (_: DateTimeParseException) {
                    malformed("expires_at")
                }
            return Token(field("access_token"), expiresAt, field("bucket"), field("object_prefix"))
        }
    }
}

internal class FusionTokenException(message: String) : IOException(message)

class FusionUploadDisabledException(val reason: String) : IOException("Fusion copy is disabled.")

private fun sleepFor(duration: Duration) = Thread.sleep(duration)
