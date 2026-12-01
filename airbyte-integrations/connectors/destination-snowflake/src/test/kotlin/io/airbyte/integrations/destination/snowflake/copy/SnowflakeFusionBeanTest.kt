/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.copy

import io.airbyte.integrations.destination.snowflake.SnowflakeBeanFactory
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.mockk.mockk
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables

class SnowflakeFusionBeanTest {
    @TempDir private lateinit var temp: Path
    private val id = UUID(0, 1)
    private val tokenFile
        get() = temp.resolve("token.json")

    @Test
    fun `no Fusion configuration disables copy`() {
        EnvironmentVariables()
            .remove("AIRBYTE_FUSION_ENABLED")
            .remove("AIRBYTE_FUSION_GCS_ENABLED")
            .execute<Unit> { assertSame(DisabledSnowflakeS3Copy, copy()) }
    }

    @Test
    fun `legacy S3 variables alone disable copy`() {
        EnvironmentVariables()
            .remove("AIRBYTE_FUSION_GCS_ENABLED")
            .set("AIRBYTE_FUSION_ENABLED", "true")
            .set("AIRBYTE_FUSION_S3_ROLE_ARN", "legacy-role")
            .set("AIRBYTE_FUSION_S3_BUCKET", "legacy-bucket")
            .set("AIRBYTE_FUSION_S3_REGION", "legacy-region")
            .execute<Unit> {
                assertSame(DisabledSnowflakeS3Copy, copy())
            }
    }

    @Test
    fun `disabled token file disables copy`() {
        tokenFile.writeText("""{"disabled":true,"reason":"not_enabled"}""")
        enabledEnvironment().execute<Unit> {
            assertSame(DisabledSnowflakeS3Copy, copy())
        }
    }

    @Test
    fun `GCS token file enables copy`() {
        val prefix =
            "fusion/organizations/$id/workspaces/$id/sources/$id/connections/$id/destinations/$id/syncs/"
        tokenFile.writeText(
            """{"access_token":"fixture","expires_at":"${Instant.now().plusSeconds(1860)}","bucket":"test","object_prefix":"$prefix"}""",
        )
        enabledEnvironment().execute<Unit> {
            copy().use { assertTrue(it is EnabledSnowflakeS3Copy) }
        }
    }

    private fun copy(): SnowflakeS3Copy =
        SnowflakeBeanFactory().snowflakeS3Copy(mockk(), mockk(), ConfiguredAirbyteCatalog())

    private fun enabledEnvironment() =
        EnvironmentVariables()
            .remove("AIRBYTE_FUSION_ENABLED")
            .set("AIRBYTE_FUSION_GCS_ENABLED", "true")
            .set("AIRBYTE_FUSION_GCS_TOKEN_FILE", tokenFile.toString())
            .set("AIRBYTE_FUSION_GCS_ENDPOINT", "https://127.0.0.1:1")
            .apply {
                for (part in
                    listOf("ORGANIZATION", "WORKSPACE", "SOURCE", "CONNECTION", "DESTINATION")) {
                    set("AIRBYTE_${part}_ID", id.toString())
                }
            }
}
