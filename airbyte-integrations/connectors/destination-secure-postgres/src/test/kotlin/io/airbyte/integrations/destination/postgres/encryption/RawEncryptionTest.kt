/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.*
import io.airbyte.cdk.load.schema.model.*
import io.airbyte.integrations.destination.postgres.config.SecurePostgresCatalogFactory
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RawEncryptionTest {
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
                        "users",
                        "users-v1",
                        listOf(EncryptionFieldPolicy("/email", "email-v1")),
                    ),
                ),
        )
    private val manifest =
        ApprovedManifest(
            id = "schema-v1",
            streams =
                listOf(
                    ApprovedStream(
                        "app",
                        "users",
                        mapOf(
                            "/id" to
                                ApprovedField(LogicalType.INTEGER, false, FieldAction.CLEARTEXT),
                            "/email" to
                                ApprovedField(LogicalType.STRING, true, FieldAction.ENCRYPT),
                        ),
                    ),
                ),
        )
    private val stream =
        DestinationStream(
            "app",
            "users",
            0,
            0,
            1,
            NamespaceMapper(),
            StreamTableSchema(
                TableNames(finalTableName = TableName("public", "raw_users")),
                ColumnSchema(
                    mapOf(
                        "email" to FieldType(StringType, true),
                        "id" to FieldType(IntegerType, false),
                    ),
                    mapOf("email" to "email", "id" to "id"),
                    mapOf("_airbyte_data" to ColumnType("jsonb", false)),
                ),
                Append,
            ),
        )

    private fun compile(source: DestinationStream = stream, raw: Boolean = true) =
        SecurePostgresCatalogFactory()
            .compile(DestinationCatalog(listOf(source)), settings, registry, rawTablesOnly = raw)

    @Test
    fun `raw schema is retained and its storage context has a distinct fingerprint`() {
        val compiled = compile()
        assertTrue(compiled.rawTablesOnly)
        EncryptionRuntime.validateSupported(compiled)
        assertEquals(
            stream.tableSchema.columnSchema.copy(
                finalSchema =
                    stream.tableSchema.columnSchema.finalSchema +
                        (TinkFieldEncryptor.KEYSET_COLUMN to ColumnType("bytea", true)),
            ),
            compiled.catalog.streams.single().tableSchema.columnSchema,
        )
        val typed =
            stream.copy(
                tableSchema =
                    stream.tableSchema.copy(
                        columnSchema =
                            stream.tableSchema.columnSchema.copy(
                                finalSchema = mapOf("email" to ColumnType("varchar", true)),
                            ),
                    ),
            )
        assertThrows<ConfigErrorException> { compile(typed) }
        assertThrows<ConfigErrorException> { compile(stream, raw = false) }
    }

    @Test
    fun `encrypted raw mode accepts full overwrite but rejects dedup and hybrid refresh`() {
        val overwrite = stream.copy(tableSchema = stream.tableSchema.copy(importType = Overwrite))
        for (generation in listOf(0L, 1L, 7L)) {
            EncryptionRuntime.validateSupported(compile(overwrite.copy(
                generationId = generation, minimumGenerationId = generation,
            )))
        }
        EncryptionRuntime.validateSupported(compile(stream.copy(generationId = 1, minimumGenerationId = 1)))
        for (unsupported in listOf(
            stream.copy(tableSchema = stream.tableSchema.copy(importType = Dedupe(listOf(listOf("id")), listOf("id")))),
            stream.copy(generationId = 2, minimumGenerationId = 1),
            overwrite.copy(generationId = 2, minimumGenerationId = 1),
            overwrite.copy(generationId = 2, minimumGenerationId = 0),
        )) {
            assertThrows<ConfigErrorException> { EncryptionRuntime.validateSupported(compile(unsupported)) }
        }
    }

    @Test
    fun `typed dedup supports incremental and full refresh with clear PK cursor`() {
        val source = stream.copy(tableSchema = stream.tableSchema.copy(
            columnSchema = stream.tableSchema.columnSchema.copy(finalSchema = mapOf(
                "email" to ColumnType("varchar", true), "id" to ColumnType("bigint", false),
            )),
            importType = Dedupe(listOf(listOf("id")), listOf("id")),
        ))
        for ((gen, min) in listOf(1L to 0L, 2L to 2L)) {
            EncryptionRuntime.validateSupported(compile(source.copy(generationId = gen, minimumGenerationId = min), raw = false))
        }
        for (mode in listOf(
            Dedupe(listOf(listOf("id", "child")), listOf("id")),
            Dedupe(listOf(listOf("id")), listOf("id", "child")),
            Dedupe(listOf(listOf("missing")), listOf("id")),
        )) {
            assertThrows<ConfigErrorException> {
                EncryptionRuntime.validateSupported(compile(source.copy(tableSchema = source.tableSchema.copy(importType = mode)), raw = false))
            }
        }
        assertThrows<ConfigErrorException> {
            EncryptionRuntime.validateSupported(compile(source.copy(generationId = 2, minimumGenerationId = 1), raw = false))
        }
        assertThrows<ConfigErrorException> {
            compile(source.copy(tableSchema = source.tableSchema.copy(importType = Dedupe(listOf(listOf("email")), listOf("id")))), raw = false)
        }
        assertThrows<ConfigErrorException> {
            compile(source.copy(tableSchema = source.tableSchema.copy(importType = Dedupe(listOf(listOf("id")), listOf("email")))), raw = false)
        }
        assertThrows<ConfigErrorException> {
            EncryptionRuntime.validateSupported(compile(source.copy(tableSchema = source.tableSchema.copy(importType = Dedupe(emptyList(), emptyList()))), raw = false))
        }
    }

    @Test
    fun `raw cannot rename business fields into metadata or discard data during formatting`() {
        val bad =
            stream.copy(
                tableSchema =
                    stream.tableSchema.copy(
                        columnSchema =
                            stream.tableSchema.columnSchema.copy(
                                inputToFinalColumnNames =
                                    mapOf("email" to "_airbyte_raw_id", "id" to "id"),
                            ),
                    ),
            )
        assertTrue(
            assertThrows<ConfigErrorException> { compile(bad) }
                .message!!
                .contains("operational collisions"),
        )
        val source =
            stream.copy(
                tableSchema =
                    stream.tableSchema.copy(
                        columnSchema =
                            stream.tableSchema.columnSchema.copy(
                                inputSchema =
                                    mapOf(
                                        "id" to FieldType(IntegerType, false),
                                        "email" to FieldType(StringType, true),
                                        "_airbyte_data" to FieldType(StringType, true),
                                    ),
                                inputToFinalColumnNames =
                                    mapOf(
                                        "email" to "email",
                                        "id" to "id",
                                        "_airbyte_data" to "_airbyte_data",
                                    ),
                            ),
                    ),
            )
        val approval =
            manifest.copy(
                streams =
                    listOf(
                        manifest.streams
                            .single()
                            .copy(
                                fields =
                                    manifest.streams.single().fields +
                                        ("/_airbyte_data" to
                                            ApprovedField(
                                                LogicalType.STRING,
                                                true,
                                                FieldAction.CLEARTEXT,
                                            )),
                            ),
                    ),
            )
        val error =
            assertThrows<ConfigErrorException> {
                SecurePostgresCatalogFactory()
                    .compile(
                        DestinationCatalog(listOf(source)),
                        settings,
                        registry,
                        rawTablesOnly = true,
                    )
            }
        assertTrue(error.message!!.contains("operational collisions"))
    }
}
