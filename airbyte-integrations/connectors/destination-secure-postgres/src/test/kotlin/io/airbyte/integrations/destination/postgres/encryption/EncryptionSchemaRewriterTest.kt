/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.*
import io.airbyte.cdk.load.schema.model.*
import io.airbyte.integrations.destination.postgres.config.SecurePostgresCatalogFactory
import io.airbyte.integrations.destination.postgres.schema.EncryptionSchemaRewriter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EncryptionSchemaRewriterTest {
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

    private fun stream(
        name: String,
        namespace: String? = "source",
        table: String = name,
        fields: Map<String, FieldType> =
            linkedMapOf(
                "id" to FieldType(IntegerType, false),
                "email" to FieldType(StringType, true),
            ),
        output: Map<String, ColumnType> =
            linkedMapOf(
                "ID" to ColumnType("bigint", false),
                "Email Field" to ColumnType("varchar", true),
            ),
        mapping: Map<String, String> = mapOf("id" to "ID", "email" to "Email Field"),
    ): DestinationStream =
        DestinationStream(
            unmappedNamespace = namespace,
            unmappedName = name,
            generationId = 3,
            minimumGenerationId = 1,
            syncId = 42,
            namespaceMapper = NamespaceMapper(),
            tableSchema =
                StreamTableSchema(
                    TableNames(
                        finalTableName = TableName("public", table),
                        tempTableName = TableName("public", "temp_$table"),
                    ),
                    ColumnSchema(fields, mapping, output),
                    Dedupe(listOf(listOf("id")), listOf("id")),
                ),
        )

    private fun config(policies: List<EncryptionPolicy>) =
        EncryptionSpecification(
            enabled = true,
            datasetId = "dataset-v1",
            profileId = "gcp-v1",
            policies = policies,
        )

    @Test
    fun `two streams with the same source field get independent storage plans`() {
        val source = listOf(stream("users", null), stream("contacts", ""))
        val settings =
            config(
                listOf(
                    EncryptionPolicy(
                        null,
                        "users",
                        "users-v1",
                        listOf(EncryptionFieldPolicy("/email", "email-v1")),
                    ),
                    EncryptionPolicy("", "contacts", "contacts-v1", emptyList()),
                ),
            )
        val manifest =
            ApprovedManifest(
                id = "schema-v1",
                streams =
                    source.map { stream ->
                        ApprovedStream(
                            stream.unmappedNamespace,
                            stream.unmappedName,
                            mapOf(
                                "/id" to
                                    ApprovedField(
                                        LogicalType.INTEGER,
                                        false,
                                        FieldAction.CLEARTEXT,
                                    ),
                                "/email" to
                                    ApprovedField(
                                        LogicalType.STRING,
                                        true,
                                        if (stream.unmappedName == "users") FieldAction.ENCRYPT
                                        else FieldAction.CLEARTEXT,
                                    ),
                            ),
                        )
                    },
            )
        val result =
            SecurePostgresCatalogFactory().compile(DestinationCatalog(source), settings, registry)
        assertEquals(
            "bytea",
            result.catalog.streams[0]
                .tableSchema
                .columnSchema
                .finalSchema
                .getValue("Email Field")
                .type,
        )
        assertEquals(
            "varchar",
            result.catalog.streams[1]
                .tableSchema
                .columnSchema
                .finalSchema
                .getValue("Email Field")
                .type,
        )
        result.catalog.streams.zip(source).forEach { (rewritten, original) ->
            assertSame(
                original.tableSchema.columnSchema.inputSchema,
                rewritten.tableSchema.columnSchema.inputSchema,
            )
            assertSame(
                original.tableSchema.columnSchema.inputToFinalColumnNames,
                rewritten.tableSchema.columnSchema.inputToFinalColumnNames,
            )
            assertEquals(original.tableSchema.tableNames, rewritten.tableSchema.tableNames)
            assertEquals(original.tableSchema.importType, rewritten.tableSchema.importType)
            assertEquals(
                original.airbyteValueProxyFieldAccessors.toList(),
                rewritten.airbyteValueProxyFieldAccessors.toList(),
            )
            assertEquals(original.generationId, rewritten.generationId)
            assertEquals(original.minimumGenerationId, rewritten.minimumGenerationId)
            assertEquals(original.syncId, rewritten.syncId)
        }
        assertEquals(
            "varchar",
            source[0].tableSchema.columnSchema.finalSchema.getValue("Email Field").type,
        )
    }

    @Test
    fun `nested-only encryption keeps parent JSONB and whole-object encryption changes storage only`() {
        val fields =
            mapOf(
                "id" to FieldType(IntegerType, false),
                "profile" to
                    FieldType(
                        ObjectType(
                            linkedMapOf(
                                "email" to FieldType(StringType, true),
                                "age" to FieldType(IntegerType, true),
                            ),
                        ),
                        true,
                    ),
            )
        val source =
            stream(
                "users",
                fields = fields,
                output =
                    mapOf(
                        "ID" to ColumnType("bigint", false),
                        "Profile" to ColumnType("jsonb", true),
                    ),
                mapping = mapOf("id" to "ID", "profile" to "Profile"),
            )
        fun compile(whole: Boolean): CompiledPair {
            val path = if (whole) "/profile" else "/profile/email"
            val settings =
                config(
                    listOf(
                        EncryptionPolicy(
                            "source",
                            "users",
                            "users-v1",
                            listOf(
                                EncryptionFieldPolicy(
                                    path,
                                    "profile-v1",
                                    if (whole) StorageEncoding.BYTEA
                                    else StorageEncoding.JSONB_NODE,
                                ),
                            ),
                        ),
                    ),
                )
            val approved =
                mutableMapOf(
                    "/id" to ApprovedField(LogicalType.INTEGER, false, FieldAction.CLEARTEXT),
                    path to
                        ApprovedField(
                            if (whole) LogicalType.JSON else LogicalType.STRING,
                            true,
                            FieldAction.ENCRYPT,
                        ),
                )
            if (!whole)
                approved["/profile/age"] =
                    ApprovedField(LogicalType.INTEGER, true, FieldAction.CLEARTEXT)
            val result =
                SecurePostgresCatalogFactory()
                    .compile(DestinationCatalog(listOf(source)), settings, registry)
            return CompiledPair(result.catalog.streams.single(), result.plans.values.single())
        }
        val nested = compile(false)
        assertEquals(
            "jsonb",
            nested.stream.tableSchema.columnSchema.finalSchema.getValue("Profile").type,
        )
        assertEquals(
            "bytea",
            compile(true).stream.tableSchema.columnSchema.finalSchema.getValue("Profile").type,
        )
        assertThrows<ConfigErrorException> {
            EncryptionSchemaRewriter()
                .rewrite(
                    source,
                    nested.plan.copy(mappedIdentity = StreamIdentity("wrong", "users")),
                )
        }
        assertThrows<ConfigErrorException> {
            EncryptionSchemaRewriter()
                .rewrite(
                    source,
                    nested.plan.copy(
                        fields = nested.plan.fields.map { it.copy(columnName = "wrong") },
                    ),
                )
        }
    }

    @Test
    fun `BYTEA migrations cannot be implemented by automatic ALTER TYPE`() {
        for ((old, new) in
            listOf(
                "varchar" to "bytea",
                "jsonb" to "bytea",
                "bytea" to "varchar",
                "bytea" to "jsonb",
            )) {
            assertThrows<ConfigErrorException> {
                EncryptionSchemaRewriter.validateTypeTransition(
                    ColumnType(old, true),
                    ColumnType(new, true),
                )
            }
        }
        EncryptionSchemaRewriter.validateTypeTransition(
            ColumnType("bytea", true),
            ColumnType("BYTEA", true),
        )
        EncryptionSchemaRewriter.validateTypeTransition(
            ColumnType("varchar", true),
            ColumnType("varchar", false),
        )
    }

    private data class CompiledPair(val stream: DestinationStream, val plan: EncryptionPlan)
}
