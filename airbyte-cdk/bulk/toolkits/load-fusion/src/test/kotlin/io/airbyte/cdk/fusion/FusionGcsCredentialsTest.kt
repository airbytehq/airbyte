/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.fusion

import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FusionGcsCredentialsTest {
    @TempDir private lateinit var temp: Path
    private val file
        get() = temp.resolve("token.json")

    private val start = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    private val clock = TestClock(start)
    private val bucket = "test-archive"
    private val prefix = "fusion/test/syncs/"
    private val token = "fixture-bearer-value"

    @Test
    fun `valid file and 31 minute token use recorded expiry`() {
        val expiry = start.plusSeconds(31 * 60)
        write(expiry, token)
        val result = FusionGcsCredentials.readAtStartup(file) as FusionGcsCredentials.Token
        assertEquals(expiry, result.expiresAt)
        assertEquals(bucket, result.bucket)
        assertEquals(prefix, result.objectPrefix)
        assertFalse(result.toString().contains(token))
        val credentials = credentials().credentials()
        credentials.refresh()
        assertEquals(expiry, credentials.accessToken.expirationTime.toInstant())
        assertFalse(credentials.toString().contains(token))
    }

    @Test
    fun `startup reads every two seconds and accepts a file thirty seconds late`() {
        var reads = 0
        val result =
            FusionGcsCredentials.readAtStartup(file, clock) { delay ->
                assertEquals(Duration.ofSeconds(2), delay)
                clock.advance(delay)
                if (++reads == 15) write(start.plusSeconds(1800), token)
            }
        assertTrue(result is FusionGcsCredentials.Token)
        assertEquals(start.plusSeconds(30), clock.instant())
    }

    @Test
    fun `startup times out with the path after five minutes`() {
        val error =
            assertThrows(FusionTokenException::class.java) {
                FusionGcsCredentials.readAtStartup(file, clock, clock::advance)
            }
        assertTrue(error.message!!.contains(file.toString()))
        assertEquals(start.plusSeconds(300), clock.instant())
    }

    @Test
    fun `refresh rereads files within its five minute margin`() {
        write(start.plusSeconds(240), token)
        val credentials = credentials().credentials()
        assertEquals(listOf("Bearer $token"), credentials.getRequestMetadata(null)["Authorization"])
        write(start.plusSeconds(1860), "renewed")
        assertEquals(
            listOf("Bearer renewed"),
            credentials.getRequestMetadata(null)["Authorization"],
        )
    }

    @Test
    fun `disabled marker aborts credential refresh without waiting`() {
        write(start.plusSeconds(1860), token)
        val credentials = credentials { error("Unexpected credential poll: $it") }
        credentials.readUsableToken()
        file.writeText("""{"disabled":true,"reason":"not_enabled"}""")

        val error =
            assertThrows(FusionUploadDisabledException::class.java) {
                credentials.readUsableToken()
            }
        assertEquals("not_enabled", error.reason)
    }

    @Test
    fun `disabled marker aborts a refresh already waiting for a replacement token`() {
        write(start, token)
        var polls = 0
        val credentials = credentials {
            assertEquals(1, ++polls)
            file.writeText("""{"disabled":true,"reason":"not_enabled"}""")
        }

        assertThrows(FusionUploadDisabledException::class.java) { credentials.readUsableToken() }
        assertEquals(1, polls)
    }

    @Test
    fun `scope changes still fail credential refresh`() {
        write(start.plusSeconds(1860), token)
        val credentials =
            FusionGcsCredentials(file, bucket, "different/scope/", clock) {
                error("Unexpected credential poll: $it")
            }

        val error = assertThrows(FusionTokenException::class.java) { credentials.readUsableToken() }
        assertEquals("Fusion GCS token scope changed at $file", error.message)
    }

    @Test
    fun `expired token is reread every five seconds up to ten minutes after its expiry`() {
        val oldExpiry = start.minusSeconds(1)
        write(oldExpiry, token)
        val expected = start.plusSeconds(1860)
        var retries = 0
        val access = credentials { delay ->
            assertEquals(Duration.ofSeconds(5), delay)
            clock.advance(delay)
            if (++retries == 108) write(expected, "renewed")
        }
            .readUsableToken()
        assertEquals(expected, access.expirationTime.toInstant())
        assertEquals("renewed", access.tokenValue)
    }

    @Test
    fun `missing refresh gives the expiry error exactly ten minutes after expiry`() {
        write(start.plusSeconds(60), token)
        val error =
            assertThrows(FusionTokenException::class.java) {
                credentials().readUsableToken()
            }
        val expiry = start.plusSeconds(60)
        assertEquals(expiry.plusSeconds(600), clock.instant())
        assertEquals(
            "Fusion GCS token at $file expired at $expiry and was not refreshed",
            error.message,
        )
        assertFalse(error.stackTraceToString().contains(token))
    }

    @Test
    fun `malformed file reports the field without exposing the token or parser input`() {
        file.writeText(
            """{"access_token":"$token","expires_at":"$token","bucket":"$bucket","object_prefix":"$prefix"}""",
        )
        val fieldError =
            assertThrows(FusionTokenException::class.java) {
                FusionGcsCredentials.readAtStartup(file)
            }
        assertTrue(fieldError.message!!.contains("expires_at"))
        assertFalse(fieldError.stackTraceToString().contains(token))
        file.writeText("""{"access_token":"$token"""")
        val parseError =
            assertThrows(FusionTokenException::class.java) {
                FusionGcsCredentials.readAtStartup(file)
            }
        assertFalse(parseError.stackTraceToString().contains(token))
    }

    private fun credentials(sleep: (Duration) -> Unit = clock::advance) =
        FusionGcsCredentials(file, bucket, prefix, clock, sleep)

    private fun write(expiresAt: Instant, token: String) {
        file.writeText(
            """{"access_token":"$token","expires_at":"$expiresAt","bucket":"$bucket","object_prefix":"$prefix"}""",
        )
    }

    private class TestClock(private var now: Instant) : Clock() {
        override fun instant() = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)

        fun advance(duration: Duration) {
            now = now.plus(duration)
        }
    }
}
