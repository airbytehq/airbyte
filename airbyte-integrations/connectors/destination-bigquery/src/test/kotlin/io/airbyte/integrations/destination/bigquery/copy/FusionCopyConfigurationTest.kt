/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.fusion.FusionConfiguration
import io.mockk.mockk
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FusionCopyConfigurationTest {
    @TempDir lateinit var directory: Path
    private val token
        get() = directory.resolve("token.json")

    @Test
    fun `write uses the token file and passes through the test endpoint`() {
        writeFusionToken(token)
        val env =
            fusionEnvironment(token) + ("AIRBYTE_FUSION_GCS_ENDPOINT" to "http://localhost:12345")
        val archive = mockk<BigqueryFusionCopy>()
        var captured: FusionConfiguration? = null
        assertSame(
            archive,
            BigqueryFusionCopyFactory.createForOperation("write", env) {
                captured = it
                archive
            },
        )
        val config = requireNotNull(captured)
        assertEquals("platform-bucket", config.bucket)
        assertEquals("fusion", config.prefix)
        assertEquals(token, config.tokenFile)
        assertEquals("http://localhost:12345", config.endpoint)
        assertEquals(FUSION_ID, config.sourceId)
    }

    @Test
    fun `disabled files and old launchers leave the copy off`() {
        Files.writeString(token, """{"disabled":true,"reason":"not enrolled"}""")
        assertSame(DisabledBigqueryFusionCopy, copy("write", fusionEnvironment(token)))
        assertSame(
            DisabledBigqueryFusionCopy,
            copy(
                "write",
                mapOf("AIRBYTE_FUSION_ENABLED" to "true", "AIRBYTE_FUSION_S3_BUCKET" to "old"),
            ),
        )
        assertSame(
            DisabledBigqueryFusionCopy,
            copy("write", mapOf("AIRBYTE_FUSION_GCS_ENABLED" to "false")),
        )
    }

    @Test
    fun `spec and check ignore even invalid enabled configuration`() {
        for (operation in listOf("spec", "check", "discover")) {
            assertSame(
                DisabledBigqueryFusionCopy,
                copy(operation, mapOf("AIRBYTE_FUSION_GCS_ENABLED" to "true")),
            )
        }
    }

    @Test
    fun `missing path or mismatched scope fails enabled writes`() {
        val env = fusionEnvironment(token)
        assertThrows(SystemErrorException::class.java) {
            copy("write", env - "AIRBYTE_FUSION_GCS_TOKEN_FILE")
        }
        writeFusionToken(token, prefix = "${fusionObjectPrefix}other/")
        assertThrows(SystemErrorException::class.java) { copy("write", env) }
        Files.writeString(token, "{not JSON")
        assertThrows(SystemErrorException::class.java) { copy("write", env) }
    }

    @Test
    fun `token file arriving thirty seconds late enables the copy`() {
        val scheduled = Executors.newSingleThreadScheduledExecutor()
        try {
            val staged = writeFusionToken(directory.resolve("pending.json"))
            val write =
                scheduled.schedule({ Files.move(staged, token, ATOMIC_MOVE) }, 30, TimeUnit.SECONDS)
            val enabled = mockk<BigqueryFusionCopy>()
            assertSame(
                enabled,
                BigqueryFusionCopyFactory.createForOperation("write", fusionEnvironment(token)) {
                    enabled
                },
            )
            write.get(1, TimeUnit.SECONDS)
        } finally {
            scheduled.shutdownNow()
        }
    }

    private fun copy(operation: String, env: Map<String, String>): BigqueryFusionCopy =
        BigqueryFusionCopyFactory.createForOperation(operation, env) {
            error("Copy must not be constructed")
        }
}

private val FUSION_ID = UUID(0, 42)
internal val fusionObjectPrefix =
    "fusion/organizations/$FUSION_ID/workspaces/$FUSION_ID/sources/$FUSION_ID/connections/$FUSION_ID/destinations/$FUSION_ID/syncs/"

internal fun fusionEnvironment(token: Path): Map<String, String> =
    mapOf(
        "AIRBYTE_FUSION_GCS_ENABLED" to "true",
        "AIRBYTE_FUSION_GCS_TOKEN_FILE" to token.toString(),
    ) +
        listOf("ORGANIZATION", "WORKSPACE", "SOURCE", "CONNECTION", "DESTINATION").associate {
            "AIRBYTE_${it}_ID" to FUSION_ID.toString()
        }

internal fun writeFusionToken(
    path: Path,
    prefix: String = fusionObjectPrefix,
    token: String = "test-token",
): Path =
    Files.writeString(
        path,
        """{"access_token":"$token","expires_at":"${Instant.now().plusSeconds(1860)}","bucket":"platform-bucket","object_prefix":"$prefix","future_field":1}""",
    )
