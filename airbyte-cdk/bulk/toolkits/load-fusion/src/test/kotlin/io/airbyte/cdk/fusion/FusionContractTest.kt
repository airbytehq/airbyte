/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.fusion

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FusionContractTest {
    private val id = UUID.fromString("12345678-1234-1234-1234-123456789012")
    private val identity =
        listOf("ORGANIZATION", "WORKSPACE", "SOURCE", "CONNECTION", "DESTINATION").associate {
            "AIRBYTE_${it}_ID" to id.toString()
        }
    private val legacy =
        mapOf(
            "AIRBYTE_FUSION_ENABLED" to "true",
            "AIRBYTE_FUSION_S3_ROLE_ARN" to "legacy-role",
            "AIRBYTE_FUSION_S3_BUCKET" to "legacy-bucket",
            "AIRBYTE_FUSION_S3_REGION" to "legacy-region",
            "AIRBYTE_FUSION_S3_PREFIX" to "legacy-prefix",
            "AWS_ASSUME_ROLE_ACCESS_KEY_ID" to "unused-key",
            "AWS_ASSUME_ROLE_SECRET_ACCESS_KEY" to "unused-secret",
            "AWS_ASSUME_ROLE_EXTERNAL_ID" to "unused-external-id",
        )
    @TempDir private lateinit var temp: Path
    private val tokenFile
        get() = temp.resolve("token.json")

    private val env
        get() =
            identity +
                mapOf(
                    "AIRBYTE_FUSION_GCS_ENABLED" to "true",
                    "AIRBYTE_FUSION_GCS_TOKEN_FILE" to tokenFile.toString(),
                )

    private val scope =
        "/organizations/$id/workspaces/$id/sources/$id/connections/$id/destinations/$id/syncs/"

    @BeforeEach
    fun token() {
        writeToken("fusion$scope")
    }

    private fun writeToken(prefix: String) {
        tokenFile.writeText(
            """{"access_token":"fixture","expires_at":"${Instant.now().plusSeconds(1860)}","bucket":"archive","object_prefix":"$prefix","unknown":"ignored"}""",
        )
    }

    @Test
    fun `configured schema retains annotations and extracts nested keys and cursors`() {
        val mapper = ObjectMapper()
        val configured =
            mapper.readTree(
                """{
            "stream": {"json_schema": {"type": "object", "description": "preserved", "properties": {"id": {"type": "string"}}}},
            "primary_key": [["parent", "id"]],
            "cursor_field": ["updated_at"]
        }""",
            )
        val descriptor = FusionSchema.fromConfiguredStream(configured)
        assertEquals(configured["stream"]["json_schema"], descriptor["source_schema"])
        assertEquals(configured["primary_key"], mapper.valueToTree(descriptor["primary_key"]))
        assertEquals(configured["cursor_field"], mapper.valueToTree(descriptor["cursor"]))
        val defaults =
            FusionSchema.fromConfiguredStream(
                mapper.readTree(
                    """{"stream":{"json_schema":{}},"primary_key":null,"cursor_field":null}""",
                ),
            )
        assertEquals(emptyList<Any>(), defaults["primary_key"])
        assertEquals(emptyList<Any>(), defaults["cursor"])
        assertThrows(IllegalArgumentException::class.java) {
            FusionSchema.fromConfiguredStream(mapper.readTree("{}"))
        }
    }

    @Test
    fun `disabled needs no archive configuration`() {
        assertNull(FusionConfiguration.fromEnvironment(emptyMap()))
        assertNull(FusionConfiguration.fromEnvironment(legacy))
        assertNull(
            FusionConfiguration.fromEnvironment(env + ("AIRBYTE_FUSION_GCS_ENABLED" to "FALSE")),
        )
        assertNull(
            FusionConfiguration.fromEnvironment(env + ("AIRBYTE_FUSION_GCS_ENABLED" to "yes")),
        )
        assertNotNull(
            FusionConfiguration.fromEnvironment(env + ("AIRBYTE_FUSION_GCS_ENABLED" to "TRUE")),
        )
        assertNull(
            FusionConfiguration.fromEnvironment(
                mapOf(
                    "AIRBYTE_S3_COPY_ENABLED" to "true",
                    "AIRBYTE_S3_COPY_BUCKET" to "archive",
                ),
            ),
        )
    }

    @Test
    fun `enabled requires actual platform identity`() {
        for (variable in identity.keys + "AIRBYTE_FUSION_GCS_TOKEN_FILE") {
            val missing =
                assertThrows(IllegalStateException::class.java) {
                    FusionConfiguration.fromEnvironment(env - variable)
                }
            assertTrue(missing.message!!.contains(variable))
        }
        val invalid =
            assertThrows(IllegalArgumentException::class.java) {
                FusionConfiguration.fromEnvironment(env + ("AIRBYTE_SOURCE_ID" to "1-1-1-1-1"))
            }
        assertTrue(invalid.message!!.contains("AIRBYTE_SOURCE_ID"))
        val relative =
            assertThrows(IllegalArgumentException::class.java) {
                FusionConfiguration.fromEnvironment(
                    env + ("AIRBYTE_FUSION_GCS_TOKEN_FILE" to "token.json"),
                )
            }
        assertTrue(relative.message!!.contains("AIRBYTE_FUSION_GCS_TOKEN_FILE"))
    }

    @Test
    fun `token file config ignores legacy values and disabled form turns off copy`() {
        writeToken("revised/fusion$scope")
        val endpoint = "http://127.0.0.1:1111"
        val config =
            FusionConfiguration.fromEnvironment(
                env + legacy + ("AIRBYTE_FUSION_GCS_ENDPOINT" to endpoint),
            )!!
        assertEquals("archive", config.bucket)
        assertEquals("revised/fusion", config.prefix)
        assertEquals(tokenFile, config.tokenFile)
        assertEquals(endpoint, config.endpoint)
        tokenFile.writeText("""{"disabled":true,"reason":"not_enabled","extra":42}""")
        assertNull(FusionConfiguration.fromEnvironment(env + legacy))
    }

    @Test
    fun `scope must cover this destination connection and organization`() {
        for (component in listOf("destinations", "connections", "organizations")) {
            val other = "fusion" + scope.replace("/$component/$id/", "/$component/${UUID(0, 0)}/")
            writeToken(other)
            val invalid =
                assertThrows(IllegalArgumentException::class.java) {
                    FusionConfiguration.fromEnvironment(env)
                }
            assertEquals("Fusion token scope $other does not cover fusion$scope", invalid.message)
        }
    }

    @Test
    fun `run paths preserve platform hierarchy and encode UTF8 key components`() {
        val config = FusionConfiguration.fromEnvironment(env)!!
        assertEquals(
            "fusion/organizations/$id/workspaces/$id/sources/$id/connections/$id/destinations/$id/syncs/streams/public/a%2Fb%20%C3%A9/runs/$id/42/",
            FusionPaths.run(config, "public", "a/b é", id, 42),
        )
        assertEquals("%2E%2E", FusionPaths.escape(".."))
        assertEquals("a.b", FusionPaths.escape("a.b"))
        assertThrows(IllegalArgumentException::class.java) {
            FusionPaths.run(config, "public", "é".repeat(200), id, 42)
        }
    }

    @Test
    fun `namespace paths distinguish null empty literal sentinels and escaped namespaces`() {
        val config = FusionConfiguration.fromEnvironment(env)!!
        val namespaces =
            mapOf(
                null to "~null",
                "" to "~empty",
                "~null" to "%7Enull",
                "~empty" to "%7Eempty",
                "%7Enull" to "%257Enull",
                "a/b" to "a%2Fb",
                "a%2Fb" to "a%252Fb",
                "é雪" to "%C3%A9%E9%9B%AA",
                "." to "%2E",
                ".." to "%2E%2E",
                "a~b" to "a%7Eb",
            )
        val paths = namespaces.map { (namespace, encoded) ->
            val path = FusionPaths.run(config, namespace, "orders", id, 42)
            assertEquals(
                "fusion/organizations/$id/workspaces/$id/sources/$id/connections/$id/destinations/$id/syncs/streams/$encoded/orders/runs/$id/42/",
                path,
            )
            for (suffix in
                listOf("schema.json", "batches/$id.csv.gz", "batches/stream_complete.json")) {
                assertTrue((path + suffix).startsWith("fusion$scope"))
            }
            path
        }
        assertEquals(namespaces.size, paths.toSet().size)
    }

    @Test
    fun `namespace and stream name remain separate escaped path components`() {
        val config = FusionConfiguration.fromEnvironment(env)!!
        val path = FusionPaths.run(config, "a/b é", "c/d 雪~", id, 42)
        assertTrue(path.endsWith("/streams/a%2Fb%20%C3%A9/c%2Fd%20%E9%9B%AA~/runs/$id/42/"))
        assertNotEquals(
            FusionPaths.run(config, "a/b", "c", id, 42),
            FusionPaths.run(config, "a", "b/c", id, 42),
        )
        assertThrows(IllegalArgumentException::class.java) {
            FusionPaths.run(config, "namespace", "", id, 42)
        }
    }

    @Test
    fun `namespace paths enforce exact UTF8 key limit including reserved batch suffix`() {
        writeToken("préfix$scope")
        val config = FusionConfiguration.fromEnvironment(env)!!
        val suffix = "batches/$id.jsonl.gz"
        val baseline = FusionPaths.run(config, "n", "orders", id, 42) + suffix
        val namespaceLength = 1 + 1024 - baseline.toByteArray(Charsets.UTF_8).size
        val namespace = "n".repeat(namespaceLength)
        val maxKey = FusionPaths.run(config, namespace, "orders", id, 42) + suffix
        assertEquals(1024, maxKey.toByteArray(Charsets.UTF_8).size)
        assertTrue(maxKey.startsWith("préfix$scope"))
        assertThrows(IllegalArgumentException::class.java) {
            FusionPaths.run(config, namespace + "n", "orders", id, 42)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FusionPaths.run(config, "é".repeat(200), "orders", id, 42)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FusionPaths.run(config, "n", "é".repeat(200), id, 42)
        }
    }

    @Test
    fun `schema identity cannot be overwritten and completion stays minimal`() {
        val metadata = FusionMetadata(FusionConfiguration.fromEnvironment(env)!!, id, 42)
        val descriptor =
            mapOf(
                "source_schema" to mapOf("type" to "object"),
                "primary_key" to listOf(listOf("id")),
                "cursor" to listOf("updated_at"),
                "organization_id" to "incorrect",
                "generation_id" to -1,
            )
        val schema = metadata.schema(descriptor, "hash", 7, 8)
        assertEquals(id, schema["organization_id"])
        assertEquals(7L, schema["generation_id"])
        assertEquals(descriptor["source_schema"], schema["source_schema"])
        assertEquals(descriptor["primary_key"], schema["primary_key"])
        assertEquals(descriptor["cursor"], schema["cursor"])
        assertEquals(mapOf("job_id" to 8L), metadata.streamComplete(8))
        assertEquals(
            mapOf("job_id" to 8L, "min_generation_id" to 0L),
            metadata.streamComplete(8, 0),
        )
        assertEquals(mapOf("job_id" to 8L), metadata.streamComplete(8, -1))
        assertEquals(
            mapOf("job_id" to 8L, "min_generation_id" to 7L),
            metadata.streamComplete(8, 7),
        )
        assertThrows(IllegalArgumentException::class.java) {
            metadata.schema(descriptor - "source_schema", "hash", 7, 8)
        }
        val batch = metadata.batch("stream", 7, 8, "hash", 9, id)
        assertEquals(schema["organization_id"].toString(), batch["organization-id"])
        assertEquals("9", batch["record-count"])
    }
}
