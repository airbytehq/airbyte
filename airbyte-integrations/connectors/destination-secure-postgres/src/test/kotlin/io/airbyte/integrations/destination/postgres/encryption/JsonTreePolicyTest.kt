/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.*
import io.airbyte.cdk.load.schema.model.*
import io.airbyte.integrations.destination.postgres.config.SecurePostgresCatalogFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JsonTreePolicyTest {
    private val codec = TypedFieldCodec()
    private val registry =
        ProfileRegistry(
            profiles =
                mapOf(
                    "gcp-v1" to
                        EncryptionProfile(
                            kmsKeyUri =
                                "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
                        ),
                ),
        )
    private val rawId = "00000000-0000-4000-8000-000000000001"
    private val schema =
        linkedMapOf(
            "id" to FieldType(IntegerType, false),
            "attachments" to FieldType(ArrayTypeWithoutSchema, true),
            "fields" to FieldType(ObjectTypeWithoutSchema, true),
            "clear" to FieldType(ObjectTypeWithoutSchema, true),
            "price" to FieldType(IntegerType, true),
        )
    private val stream =
        DestinationStream(
            "app",
            "issues",
            0,
            0,
            1,
            NamespaceMapper(),
            StreamTableSchema(
                TableNames(finalTableName = TableName("public", "tree_issues")),
                ColumnSchema(
                    schema,
                    schema.keys.associateWith { it },
                    schema.mapValues { (_, field) ->
                        ColumnType(
                            if (field.type == IntegerType) "bigint" else "jsonb",
                            field.nullable,
                        )
                    },
                ),
                Append,
            ),
        )

    private fun node(text: String) = codec.parseJson(text.toByteArray()) as ObjectNode

    private fun compile(vararg paths: String) =
        SecurePostgresCatalogFactory()
            .compile(
                DestinationCatalog(listOf(stream)),
                EncryptionSpecification(
                    enabled = true,
                    datasetId = "dataset-v1",
                    profileId = "gcp-v1",
                    policies =
                        listOf(
                            EncryptionPolicy(
                                "app",
                                "issues",
                                "issues-v1",
                                paths.mapIndexed { index, path ->
                                    EncryptionFieldPolicy(
                                        path,
                                        "field-$index-v1",
                                        if (JsonFieldPath.parse(path).segments.size == 1)
                                            StorageEncoding.BYTEA
                                        else StorageEncoding.JSONB_NODE,
                                    )
                                },
                            ),
                        ),
                ),
                registry,
            )

    @Test
    fun `wildcard is array-only and overlap detection includes concrete indexes`() {
        assertTrue(
            JsonFieldPath.parse("/attachments/*/filename")
                .overlaps(JsonFieldPath.parse("/attachments/0/filename")),
        )
        assertTrue(
            JsonFieldPath.parse("/attachments")
                .overlaps(JsonFieldPath.parse("/attachments/*/filename")),
        )
        assertFalse(
            JsonFieldPath.parse("/attachments/*/filename")
                .overlaps(JsonFieldPath.parse("/attachments/*/size")),
        )
        assertThrows<ConfigErrorException> {
            compile("/attachments/*/filename", "/attachments/0/filename")
        }
        assertThrows<ConfigErrorException> { compile("/fields/*/filename") }
        assertThrows<ConfigErrorException> { compile("/price/x") }
        assertThrows<ConfigErrorException> { compile("/absent") }
        assertThrows<ConfigErrorException> { JsonFieldPath.parse("/*/filename") }
    }

    @Test
    fun `tree traversal preserves unknown siblings missing null arrays and original indexes`() =
        runTest {
            val compiled = compile("/attachments/*/filename", "/fields/groups/*/items/*/value")
            val plan = compiled.plans.values.single()
            val encryptor = JsonRecordEncryptor(plan, schema.keys.associateWith { it })
            val source =
                node(
                    """{"id":1,"attachments":[{"filename":"a.pdf","newEmail":"public@example.test"},{"filename":null},{"other":1}],"fields":{"groups":[{"items":[{"value":true},{"value":123456789012345678901234567890},{"value":{"x":1}}]}]},"clear":{"new":[1,2]}}""",
                )
            val original = source.deepCopy()
            StrictRecordValidator(schema).validate(source)
            val contexts = mutableListOf<EncryptionContext>()
            val types = mutableListOf<LogicalType>()
            val out =
                encryptor.transform(source, rawId) { _, type, context ->
                    contexts.add(context)
                    types.add(type)
                    byteArrayOf(1)
                }
            assertEquals(original, source)
            assertEquals(
                listOf(
                    "/attachments/0/filename",
                    "/fields/groups/0/items/0/value",
                    "/fields/groups/0/items/1/value",
                    "/fields/groups/0/items/2/value",
                ),
                contexts.map { it.concretePath },
            )
            assertEquals(
                listOf(
                    LogicalType.STRING,
                    LogicalType.BOOLEAN,
                    LogicalType.INTEGER,
                    LogicalType.JSON,
                ),
                types,
            )
            val stored =
                codec.parseJson((out.getValue("attachments") as StringValue).value.toByteArray())
            assertTrue(stored[1]["filename"].isNull)
            assertFalse(stored[2].has("filename"))
            assertEquals("public@example.test", stored[0]["newEmail"].textValue())
            assertEquals(
                source["clear"],
                codec.parseJson((out.getValue("clear") as StringValue).value.toByteArray()),
            )
            assertEquals(
                "jsonb",
                compiled.catalog.streams
                    .single()
                    .tableSchema
                    .columnSchema
                    .finalSchema
                    .getValue("attachments")
                    .type,
            )
            for (text in
                listOf(
                    "{\"id\":1}",
                    "{\"id\":1,\"attachments\":[]}",
                    "{\"id\":1,\"attachments\":null}",
                )) {
                encryptor.transform(node(text), rawId) { _, _, _ ->
                    fail("Unexpected encryption for empty/missing array")
                }
            }
        }

    @Test
    fun `whole columns use bytea and runtime types are checked before issuing writes`() = runTest {
        val compiled = compile("/price", "/fields")
        val plan = compiled.plans.values.single()
        val encryptor = JsonRecordEncryptor(plan, schema.keys.associateWith { it })
        val calls = mutableListOf<LogicalType>()
        val out =
            encryptor.transform(node("""{"id":1,"price":125,"fields":{"private":"x"}}"""), rawId) {
                _,
                t,
                c ->
                assertNull(c.concretePath)
                calls.add(t)
                byteArrayOf(1)
            }
        assertEquals(listOf(LogicalType.INTEGER, LogicalType.JSON), calls)
        assertTrue(
            out.getValue("fields") is StringValue,
        ) // BYTEA CSV representation, not original object.
        assertEquals(
            "bytea",
            compiled.catalog.streams
                .single()
                .tableSchema
                .columnSchema
                .finalSchema
                .getValue("fields")
                .type,
        )
        assertThrows<ConfigErrorException> {
            StrictRecordValidator(schema).validate(node("""{"id":1,"price":"wrong"}"""))
        }
        assertThrows<ConfigErrorException> {
            StrictRecordValidator(schema).validate(node("""{"id":1,"outsideCatalog":true}"""))
        }
        val nested =
            JsonRecordEncryptor(
                compile("/attachments/*/filename").plans.values.single(),
                schema.keys.associateWith { it },
            )
        assertThrows<ConfigErrorException> {
            nested.transform(node("""{"id":1,"attachments":{}}"""), rawId) { _, _, _ ->
                byteArrayOf(1)
            }
        }
        assertThrows<FieldEncryptionException> {
            nested.transform(node("""{"id":1,"attachments":[{"filename":"secret"}]}"""), rawId) {
                _,
                _,
                _ ->
                throw FieldEncryptionException()
            }
        }
    }

    @Test
    fun `escaped keys budgets and nested arrays have deterministic concrete paths`() {
        val value = node("""{"a/b":{"~name":[["x","y"],[]]}}""")
        val matches =
            JsonTreePolicy.matches(
                    value,
                    JsonFieldPath.parse("/a~1b/~0name/*/*"),
                    JsonTreePolicy.Budget(),
                )
                .toList()
        assertEquals(listOf("/a~1b/~0name/0/0", "/a~1b/~0name/0/1"), matches.map { it.pointer })
        val budget = JsonTreePolicy.Budget().apply { visits = JsonTreePolicy.MAX_VISITS }
        assertThrows<ConfigErrorException> {
            JsonTreePolicy.matches(value, JsonFieldPath.parse("/a~1b"), budget).toList()
        }
        val maxMatches = JsonTreePolicy.Budget().apply { this.matches = JsonTreePolicy.MAX_MATCHES }
        assertThrows<ConfigErrorException> {
            JsonTreePolicy.matches(value, JsonFieldPath.parse("/a~1b"), maxMatches).toList()
        }
    }

    @Test
    fun `Kotlin wildcard ciphertext is exported for Python roundtrip with one keyset`() = runTest {
        val compiled = compile("/attachments/*/filename", "/fields/groups/*/value")
        val plan = compiled.plans.values.single()
        val encryptor = JsonRecordEncryptor(plan, schema.keys.associateWith { it })
        AeadConfig.register()
        var wraps = 0
        val delegate = AesGcmJce(ByteArray(32) { it.toByte() })
        val kek =
            object : Aead {
                override fun encrypt(p: ByteArray, a: ByteArray): ByteArray {
                    wraps++
                    return delegate.encrypt(p, a)
                }

                override fun decrypt(c: ByteArray, a: ByteArray): ByteArray =
                    fail("Writer must not unwrap")
            }
        val writer = TinkFieldEncryptor("gcp-v1", registry, kek)
        val source =
            node(
                """{"id":1,"attachments":[{"filename":"a.pdf","size":100},{"filename":null},{"other":true},{"filename":"b.pdf"}],"fields":{"groups":[{"value":123456789012345678901234567890},{"value":0.12345678901234567890},{"value":"00123"},{"value":true},{"value":{"k":[1,null,"s"]}}]},"clear":{"added":"kept"}}""",
            )
        val out =
            encryptor.transform(source, rawId) { value, type, context ->
                writer.encrypt(value, type, context)
            }
        assertEquals(1, wraps)
        val row =
            mutableMapOf<String, Any>(
                "_airbyte_raw_id" to rawId,
                TinkFieldEncryptor.KEYSET_COLUMN to
                    ("\\x" + java.util.HexFormat.of().formatHex(writer.encryptedKeyset)),
            )
        out.forEach { (k, v) -> row[k] = (v as StringValue).value }
        val mapping =
            mapOf(
                "version" to 2,
                "dataset_id" to "dataset-v1",
                "stream_id" to "issues-v1",
                "raw_id_column" to "_airbyte_raw_id",
                "fields" to
                    plan.fields.map { field ->
                        mapOf(
                            "field_id" to field.fieldId,
                            "column" to field.columnName,
                            "storage" to "jsonb_node",
                            "path" to
                                field.path.pointer.removePrefix("/" + field.path.segments.first()),
                            "aad_path" to field.path.pointer,
                            "type" to "auto",
                            "nullable" to true,
                            "profile_ids" to listOf("gcp-v1"),
                        )
                    },
            )
        Files.createDirectories(Path.of("build/codec"))
        Files.writeString(
            Path.of("build/codec/kotlin-tree-vectors.json"),
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .writeValueAsString(
                    mapOf(
                        "registry" to registry,
                        "row" to row,
                        "mapping" to mapping,
                        "expected" to source,
                    ),
                ),
        )
    }
}
