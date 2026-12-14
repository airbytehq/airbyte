/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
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
import java.security.GeneralSecurityException
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JsonRecordEncryptorTest {
    // Only trusted synthetic fixtures reach this test helper; production Python reader is bounded.
    private fun gunzip(bytes: ByteArray): ByteArray =
        java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use {
            val result = it.readNBytes(16 * 1024 * 1024 + 1)
            check(result.size <= 16 * 1024 * 1024)
            result
        }

    private val codec = TypedFieldCodec()

    private fun node(json: String) = codec.parseJson(json.toByteArray()) as ObjectNode

    private val schema =
        linkedMapOf(
            "fields" to
                FieldType(
                    ObjectType(
                        linkedMapOf(
                            "description" to FieldType(StringType, true),
                            "status" to FieldType(StringType, false),
                            "secret" to FieldType(StringType, true),
                            "contacts" to
                                FieldType(
                                    ArrayType(
                                        FieldType(
                                            ObjectType(
                                                linkedMapOf(
                                                    "email" to FieldType(StringType, true),
                                                    "amount" to FieldType(NumberType, true),
                                                ),
                                            ),
                                            true,
                                        ),
                                    ),
                                    false,
                                ),
                        ),
                    ),
                    true,
                ),
        )
    private val approvals =
        linkedMapOf(
            "/fields/description" to ApprovedField(LogicalType.STRING, true, FieldAction.ENCRYPT),
            "/fields/status" to ApprovedField(LogicalType.STRING, false, FieldAction.CLEARTEXT),
            "/fields/secret" to ApprovedField(LogicalType.STRING, true, FieldAction.DISCARD),
            "/fields/contacts/0/email" to
                ApprovedField(LogicalType.STRING, false, FieldAction.ENCRYPT),
            "/fields/contacts/0/amount" to
                ApprovedField(LogicalType.DECIMAL, false, FieldAction.CLEARTEXT),
            "/fields/contacts/1/email" to
                ApprovedField(LogicalType.STRING, true, FieldAction.ENCRYPT),
            "/fields/contacts/1/amount" to
                ApprovedField(LogicalType.DECIMAL, true, FieldAction.CLEARTEXT),
        )
    private val approval = ApprovedStream("app", "issues", approvals)
    private val manifest = ApprovedManifest(id = "schema-v1", streams = listOf(approval))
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
    private val settings =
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
                        listOf(
                            EncryptionFieldPolicy(
                                "/fields/description",
                                "description-v1",
                                StorageEncoding.JSONB_NODE,
                            ),
                            EncryptionFieldPolicy(
                                "/fields/contacts/0/email",
                                "email-0-v1",
                                StorageEncoding.JSONB_NODE,
                            ),
                            EncryptionFieldPolicy(
                                "/fields/contacts/1/email",
                                "email-1-v1",
                                StorageEncoding.JSONB_NODE,
                            ),
                        ),
                    ),
                ),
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
                TableNames(finalTableName = TableName("public", "issues")),
                ColumnSchema(
                    schema,
                    mapOf("fields" to "mapped_fields"),
                    mapOf("mapped_fields" to ColumnType("jsonb", true)),
                ),
                Append,
            ),
        )
    private val compiled =
        SecurePostgresCatalogFactory()
            .compile(DestinationCatalog(listOf(stream)), settings, registry)
    private val plan = compiled.plans.values.single()
    private val transformer = JsonRecordEncryptor(plan, mapOf("fields" to "mapped_fields"))
    private val validator = StrictRecordValidator(schema)
    private val rawId = "00000000-0000-4000-8000-000000000001"
    private val source =
        node(
            """{"fields":{"description":"PRIVATE-CANARY\u0000🙂","status":"open","secret":"public-note","contacts":[{"email":"email-0-CANARY","amount":0.12345678901234567890},{"email":"email-1-CANARY","amount":42}]}}""",
        )

    @Test
    fun `nested encrypt preserves source JSON and decimal and authenticates concrete path`() =
        runTest {
            EncryptionRuntime.validateSupported(compiled)
            AeadConfig.register()
            val kek = AesGcmJce(ByteArray(32) { it.toByte() })
            val writer = TinkFieldEncryptor("gcp-v1", registry, kek)
            val reader =
                TinkProtoKeysetFormat.parseEncryptedKeyset(
                        writer.encryptedKeyset,
                        kek,
                        TinkFieldEncryptor.keysetAssociatedData("gcp-v1"),
                        RegistryConfiguration.get(),
                    )
                    .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            val original = source.deepCopy()
            validator.validate(source)
            val output =
                transformer.transform(source, rawId) { value, type, context ->
                    writer.encrypt(value, type, context)
                }
            val json = (output.getValue("mapped_fields") as StringValue).value
            val stored = codec.parseJson(json.toByteArray())
            assertEquals(original, source)
            assertEquals(setOf("fields"), transformer.hidden)
            assertFalse(json.contains("CANARY"))
            assertEquals("open", stored["status"].textValue())
            assertEquals("public-note", stored["secret"].textValue())
            assertEquals(source.at("/fields/contacts/0/amount"), stored.at("/contacts/0/amount"))
            val envelopes = StoredEncryptedFieldCodec(registry)
            val vectors =
                plan.fields.map { field ->
                    val context =
                        EncryptionContext(
                            "dataset-v1",
                            "issues-v1",
                            field.fieldId,
                            rawId,
                            field.path.pointer,
                        )
                    val value = stored.at(field.path.pointer.removePrefix("/fields")).textValue()
                    val parsed = envelopes.decodeJsonNode(value, context)
                    val payload =
                        gunzip(
                            reader.decrypt(
                                parsed.tinkCiphertext.toByteArray(),
                                envelopes.associatedData(parsed.header, context),
                            ),
                        )
                    assertArrayEquals(
                        codec.encode(source.at(field.path.pointer), field.logicalType!!),
                        payload,
                    )
                    for (wrong in
                        listOf(
                            context.copy(concretePath = "/fields/other"),
                            context.copy(rawId = "00000000-0000-4000-8000-000000000002"),
                        )) {
                        assertThrows<GeneralSecurityException> {
                            gunzip(
                                reader.decrypt(
                                    parsed.tinkCiphertext.toByteArray(),
                                    envelopes.associatedData(parsed.header, wrong),
                                ),
                            )
                        }
                    }
                    mapOf(
                        "node" to value,
                        "encrypted_keyset_base64" to
                            Base64.getEncoder().encodeToString(writer.encryptedKeyset),
                        "type" to field.logicalType!!.wireName,
                        "context" to
                            mapOf(
                                "dataset_id" to context.datasetId,
                                "stream_id" to context.streamId,
                                "field_id" to context.fieldId,
                                "raw_id" to context.rawId,
                                "concrete_path" to context.concretePath,
                            ),
                        "payload_base64" to java.util.Base64.getEncoder().encodeToString(payload),
                    )
                }
            Files.createDirectories(Path.of("build/codec"))
            Files.writeString(
                Path.of("build/codec/kotlin-nested-vectors.json"),
                com.fasterxml.jackson.databind
                    .ObjectMapper()
                    .writeValueAsString(mapOf("registry" to registry, "vectors" to vectors)),
            )
        }

    @Test
    fun `nullable JSON parent and node remain null without KMS and absent optional nodes stay absent`() =
        runTest {
            for (json in
                listOf(
                    "{}",
                    """{"fields":null}""",
                    """{"fields":{"description":null,"status":"open","contacts":[{"email":"ok","amount":1}]}}""",
                )) {
                val value = node(json)
                validator.validate(value)
                var calls = 0
                val out =
                    transformer.transform(value, rawId) { _, _, _ ->
                        calls++
                        byteArrayOf(1)
                    }
                if (value["fields"] == null) assertTrue(out.isEmpty())
                else if (value["fields"].isNull) assertEquals(NullValue, out["mapped_fields"])
                else {
                    val stored =
                        codec.parseJson((out["mapped_fields"] as StringValue).value.toByteArray())
                    assertTrue(stored["description"].isNull)
                    assertEquals(1, stored["contacts"].size())
                    assertEquals(1, calls)
                }
            }
        }

    @Test
    fun `clear JSON cannot be sanitized or nullified and KMS failure has no fallback`() = runTest {
        for (status in listOf("unsafe\u0000value", "ok")) {
            val value =
                source.deepCopy().also { (it["fields"] as ObjectNode).put("status", status) }
            validator.validate(value)
            if ('\u0000' in status)
                assertThrows<ConfigErrorException> {
                    transformer.transform(value, rawId) { _, _, _ -> byteArrayOf(1) }
                }
            else
                assertThrows<FieldEncryptionException> {
                    transformer.transform(value, rawId) { _, _, _ ->
                        throw FieldEncryptionException()
                    }
                }
        }
    }

    @Test
    fun `unrepresentable clear JSON numbers fail rather than being changed`() = runTest {
        val value = source.deepCopy()
        (value.at("/fields/contacts/0") as ObjectNode).put(
            "amount",
            java.math.BigDecimal("1e-16384"),
        )
        validator.validate(value)
        assertThrows<ConfigErrorException> {
            transformer.transform(value, rawId) { _, _, _ -> byteArrayOf(1) }
        }
    }

    @Test
    fun `reviewed nested examples compile with the shared profile registry`() {
        val mapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
        fun <T> load(name: String, type: Class<T>): T =
            javaClass.getResourceAsStream("/$name")!!.use { mapper.readValue(it, type) }
        val cfg = load("issues-nested-encryption.json", EncryptionSpecification::class.java)
        val profiles = load("profiles-v1.json", ProfileRegistry::class.java)
        val sampleSchema =
            mapOf(
                "fields" to
                    FieldType(
                        ObjectType(
                            linkedMapOf(
                                "description" to FieldType(StringType, true),
                                "status" to FieldType(StringType, false),
                                "internal_note" to FieldType(StringType, true),
                            ),
                        ),
                        true,
                    ),
            )
        val source =
            stream.copy(
                tableSchema =
                    stream.tableSchema.copy(
                        columnSchema =
                            stream.tableSchema.columnSchema.copy(inputSchema = sampleSchema),
                    ),
            )
        val result =
            SecurePostgresCatalogFactory()
                .compile(DestinationCatalog(listOf(source)), cfg, profiles)
        EncryptionRuntime.validateSupported(result)
        assertEquals(
            "/fields/description",
            result.plans.values.single().fields.single().path.pointer,
        )
        assertEquals(
            "jsonb",
            result.catalog.streams
                .single()
                .tableSchema
                .columnSchema
                .finalSchema
                .getValue("mapped_fields")
                .type,
        )
    }
}
