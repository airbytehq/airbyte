/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.subtle.AesGcmJce
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.data.LeafAirbyteSchemaType
import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.*
import io.airbyte.cdk.load.dataflow.aggregate.*
import io.airbyte.cdk.load.dataflow.config.model.AggregatePublishingConfig
import io.airbyte.cdk.load.dataflow.config.model.MediumConverterConfig
import io.airbyte.cdk.load.dataflow.pipeline.DataFlowPipeline
import io.airbyte.cdk.load.dataflow.pipeline.DataFlowStageIO
import io.airbyte.cdk.load.dataflow.pipeline.PipelineCompletionHandler
import io.airbyte.cdk.load.dataflow.stages.*
import io.airbyte.cdk.load.dataflow.state.PartitionKey
import io.airbyte.cdk.load.dataflow.state.StateHistogramStore
import io.airbyte.cdk.load.dataflow.state.stats.CommittedStatsStore
import io.airbyte.cdk.load.dataflow.transform.RecordDTO
import io.airbyte.cdk.load.dataflow.transform.data.ValidationResultHandler
import io.airbyte.cdk.load.dataflow.transform.medium.*
import io.airbyte.cdk.load.message.*
import io.airbyte.cdk.load.schema.model.*
import io.airbyte.cdk.load.table.ColumnNameMapping
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.cdk.protocol.AirbyteValueProtobufEncoder
import io.airbyte.integrations.destination.postgres.PostgresContainerHelper
import io.airbyte.integrations.destination.postgres.client.PostgresAirbyteClient
import io.airbyte.integrations.destination.postgres.config.*
import io.airbyte.integrations.destination.postgres.dataflow.*
import io.airbyte.integrations.destination.postgres.schema.*
import io.airbyte.integrations.destination.postgres.spec.*
import io.airbyte.integrations.destination.postgres.sql.PostgresDirectLoadSqlGenerator
import io.airbyte.integrations.destination.postgres.write.PostgresWriter
import io.airbyte.integrations.destination.postgres.write.load.PostgresInsertBuffer
import io.airbyte.integrations.destination.postgres.write.transform.*
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteRecordMessage
import io.airbyte.protocol.protobuf.AirbyteMessage.AirbyteMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteRecordMessageProtobuf
import io.mockk.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Isolated
import org.postgresql.ds.PGSimpleDataSource

@Isolated
class SecureParseWriteTest {
    // Only trusted synthetic fixtures reach this test helper; production Python reader is bounded.
    private fun gunzip(bytes: ByteArray): ByteArray =
        java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use {
            val result = it.readNBytes(16 * 1024 * 1024 + 1)
            check(result.size <= 16 * 1024 * 1024)
            result
        }

    private fun keysetReader(bytes: ByteArray): Aead =
        TinkProtoKeysetFormat.parseEncryptedKeyset(
                bytes,
                AesGcmJce(ByteArray(32) { it.toByte() }),
                TinkFieldEncryptor.keysetAssociatedData("gcp-v1"),
                RegistryConfiguration.get(),
            )
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    private val codec = TypedFieldCodec()
    private val input =
        linkedMapOf(
            "id" to FieldType(IntegerType, false),
            "clear_text" to FieldType(StringType, true),
            "clear_bigint" to FieldType(IntegerType, true),
            "email" to FieldType(StringType, true),
            "phone" to FieldType(StringType, true),
            "age" to FieldType(IntegerType, true),
            "amount" to FieldType(NumberType, true),
            "profile" to FieldType(ObjectTypeWithoutSchema, true),
            "optional" to FieldType(StringType, true),
            "missing" to FieldType(StringType, true),
            "discard" to FieldType(StringType, true),
        )
    private val protected =
        mapOf(
            "email" to LogicalType.STRING,
            "phone" to LogicalType.STRING,
            "age" to LogicalType.INTEGER,
            "amount" to LogicalType.DECIMAL,
            "profile" to LogicalType.JSON,
            "optional" to LogicalType.STRING,
            "missing" to LogicalType.STRING,
        )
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
                        protected.keys.map { EncryptionFieldPolicy("/$it", "$it-v1") },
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
                        input
                            .map { (key, value) ->
                                "/$key" to
                                    ApprovedField(
                                        protected[key]
                                            ?: if (key in setOf("id", "clear_bigint"))
                                                LogicalType.INTEGER
                                            else LogicalType.STRING,
                                        value.nullable,
                                        if (key in protected) FieldAction.ENCRYPT
                                        else if (key == "discard") FieldAction.DISCARD
                                        else FieldAction.CLEARTEXT,
                                    )
                            }
                            .toMap(),
                    ),
                ),
        )
    private val data =
        codec.parseJson(
            """{
        "id":35,"clear_text":"clear\u0000value","clear_bigint":9223372036854775808,
        "email":"protected\u0000alice@example.test","phone":"enc:v2:SOURCE-MUST-STILL-ENCRYPT",
        "age":123456789012345678901234567890,"amount":12345678901234567890.1234567890,
        "profile":{"new_descendant":{"text":"json\u0000canary","n":123456789012345678901234567890,"d":0.12345678901234567890,"flag":false,"nil":null},"key\u0000":"kept"},
        "optional":null,"discard":"DISCARDED-CANARY"
    }"""
                .toByteArray(),
        ) as ObjectNode

    private fun config() =
        PostgresConfigurationFactory()
            .makeWithoutExceptionHandling(
                Jsons.readValue(
                    """{"host":"localhost","database":"test","username":"test","ssl":false}""",
                    PostgresSpecificationOss::class.java,
                ),
            )
            .copy(encryption = settings)

    private fun compiled(table: TableName, rawMode: Boolean = false): CompiledEncryptionCatalog {
        val source =
            DestinationStream(
                "app",
                "users",
                0,
                0,
                1,
                NamespaceMapper(),
                StreamTableSchema(
                    TableNames(
                        finalTableName = table,
                        tempTableName = TableName(table.namespace, table.name + "_tmp"),
                    ),
                    ColumnSchema(
                        input,
                        input.keys.associateWith { it },
                        if (rawMode) mapOf("_airbyte_data" to ColumnType("jsonb", false))
                        else
                            input.mapValues { (_, value) ->
                                ColumnType(
                                    when (value.type) {
                                        IntegerType -> "bigint"
                                        NumberType -> "decimal"
                                        ObjectTypeWithoutSchema -> "jsonb"
                                        else -> "varchar"
                                    },
                                    value.nullable,
                                )
                            },
                    ),
                    Append,
                ),
            )
        return SecurePostgresCatalogFactory()
            .compile(
                DestinationCatalog(listOf(source)),
                settings,
                registry,
                rawTablesOnly = rawMode,
            )
    }

    private fun raw(
        compiled: CompiledEncryptionCatalog,
        proto: Boolean,
        node: ObjectNode = data.deepCopy(),
    ): DestinationRecordRaw {
        val stream = compiled.catalog.streams.single()
        val source =
            if (!proto)
                DestinationRecordJsonSource(
                    AirbyteMessage()
                        .withType(AirbyteMessage.Type.RECORD)
                        .withRecord(
                            AirbyteRecordMessage()
                                .withStream("users")
                                .withNamespace("app")
                                .withEmittedAt(1724438400000L)
                                .withData(node),
                        ),
                )
            else {
                val encoder = AirbyteValueProtobufEncoder()
                val values =
                    stream.airbyteValueProxyFieldAccessors.map { accessor ->
                        val field = node[accessor.name]
                        val type =
                            when (accessor.type) {
                                IntegerType -> LeafAirbyteSchemaType.INTEGER
                                NumberType -> LeafAirbyteSchemaType.NUMBER
                                ObjectTypeWithoutSchema,
                                is ObjectType,
                                is ArrayType -> LeafAirbyteSchemaType.JSONB
                                else -> LeafAirbyteSchemaType.STRING
                            }
                        val value: Any? =
                            when {
                                field == null || field.isNull -> null
                                field.isObject -> field.toString()
                                field.isIntegralNumber -> field.bigIntegerValue()
                                field.isBigDecimal -> field.decimalValue()
                                else -> field.textValue()
                            }
                        encoder.encode(value, type).build()
                    }
                DestinationRecordProtobufSource(
                    AirbyteMessageProtobuf.newBuilder()
                        .setRecord(
                            AirbyteRecordMessageProtobuf.newBuilder()
                                .setStreamName("users")
                                .setEmittedAtMs(1724438400000L)
                                .addAllData(values),
                        )
                        .build(),
                )
            }
        return DestinationRecordRaw(stream, source, 1500, airbyteRawId = UUID.randomUUID())
    }

    private fun stage(
        compiled: CompiledEncryptionCatalog,
        runtime: EncryptionRuntime,
        guard: EncryptionRecordGuard,
        configuration: PostgresConfiguration = config(),
    ): SecurePostgresParseStage {
        val handler = ValidationResultHandler(mockk(relaxed = true))
        val json =
            JsonConverter(
                PostgresValueCoercer(),
                handler,
                MediumConverterConfig(),
                AirbyteValueCoercer(),
            )
        val proto = ProtobufConverter(PostgresValueCoercer(), handler, MediumConverterConfig())
        return SecurePostgresParseStage(
            json,
            proto,
            SecurePostgresJsonConverter(json),
            SecurePostgresProtobufConverter(proto),
            configuration,
            EncryptionPlanStore().also { it.install(compiled) },
            runtime,
            guard,
        )
    }

    @Test
    fun `nested JSON and Protobuf fields survive masked parse CSV COPY and path bound decrypt`() =
        runTest {
            verifyNested(false)
        }

    @Test
    fun `raw nested objects remain objects through JSON and Protobuf COPY`() = runTest {
        verifyNested(true)
    }

    @Test
    fun `wildcard JSON and Protobuf survive typed COPY with concrete AAD`() = runTest {
        verifyNested(false, true)
    }

    @Test
    fun `wildcard JSON and Protobuf survive raw COPY with concrete AAD`() = runTest {
        verifyNested(true, true)
    }

    private suspend fun verifyNested(rawMode: Boolean, wildcard: Boolean = false) {
        PostgresContainerHelper.start()
        val config =
            config()
                .copy(
                    host = PostgresContainerHelper.getHost(),
                    port = PostgresContainerHelper.getPort(),
                    database = PostgresContainerHelper.getDatabaseName(),
                    username = PostgresContainerHelper.getUsername(),
                    password = PostgresContainerHelper.getPassword(),
                    legacyRawTablesOnly = rawMode,
                )
        val ds =
            PGSimpleDataSource().apply {
                setURL("jdbc:postgresql://${config.host}:${config.port}/${config.database}")
                user = config.username
                password = config.password
            }
        val manager = PostgresColumnManager(config)
        val client =
            PostgresAirbyteClient(
                ds,
                PostgresDirectLoadSqlGenerator(manager, config),
                manager,
                config,
                false,
            )
        val table = TableName("public", "p9_" + UUID.randomUUID().toString().replace("-", ""))
        val schema =
            linkedMapOf(
                "fields" to
                    FieldType(
                        ObjectType(
                            linkedMapOf(
                                "email" to FieldType(StringType, false),
                                "items" to FieldType(ArrayTypeWithoutSchema, true),
                                "age" to FieldType(IntegerType, false),
                                "status" to FieldType(StringType, false),
                                "discard" to FieldType(StringType, true),
                            ),
                        ),
                        false,
                    ),
            )
        val source =
            compiled(table)
                .catalog
                .streams
                .single()
                .copy(
                    tableSchema =
                        StreamTableSchema(
                            TableNames(finalTableName = table),
                            ColumnSchema(
                                schema,
                                mapOf("fields" to "fields"),
                                if (rawMode) mapOf("_airbyte_data" to ColumnType("jsonb", false))
                                else mapOf("fields" to ColumnType("jsonb", false)),
                            ),
                            Append,
                        ),
                )
        val settings =
            this@SecureParseWriteTest.settings.copy(
                policies =
                    listOf(
                        EncryptionPolicy(
                            "app",
                            "users",
                            "users-v1",
                            listOf(
                                EncryptionFieldPolicy(
                                    if (wildcard) "/fields/items/*/email" else "/fields/email",
                                    "email-v1",
                                    StorageEncoding.JSONB_NODE,
                                ),
                                EncryptionFieldPolicy(
                                    "/fields/age",
                                    "age-v1",
                                    StorageEncoding.JSONB_NODE,
                                ),
                            ),
                        ),
                    ),
            )
        val manifest =
            ApprovedManifest(
                id = "schema-v1",
                streams =
                    listOf(
                        ApprovedStream(
                            "app",
                            "users",
                            mapOf(
                                "/fields/email" to
                                    ApprovedField(
                                        LogicalType.STRING,
                                        false,
                                        FieldAction.ENCRYPT,
                                    ),
                                "/fields/age" to
                                    ApprovedField(
                                        LogicalType.INTEGER,
                                        false,
                                        FieldAction.ENCRYPT,
                                    ),
                                "/fields/status" to
                                    ApprovedField(
                                        LogicalType.STRING,
                                        false,
                                        FieldAction.CLEARTEXT,
                                    ),
                                "/fields/discard" to
                                    ApprovedField(
                                        LogicalType.STRING,
                                        true,
                                        FieldAction.DISCARD,
                                    ),
                            ),
                        ),
                    ),
            )
        val compiled =
            SecurePostgresCatalogFactory()
                .compile(
                    DestinationCatalog(listOf(source)),
                    settings,
                    registry,
                    rawTablesOnly = rawMode,
                )
        val stream = compiled.catalog.streams.single()
        EncryptionRuntime.validateSupported(compiled)
        val kek = AesGcmJce(ByteArray(32) { it.toByte() })
        val writer = TinkFieldEncryptor("gcp-v1", registry, kek)
        val runtime = mockk<EncryptionRuntime>()
        coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers
            {
                writer.encryptAsync(secondArg(), thirdArg(), arg(3))
            }
        coEvery { runtime.encryptedKeyset(any(), any()) } answers { writer.encryptedKeyset }
        val guard = EncryptionRecordGuard()
        val stage = stage(compiled, runtime, guard, config)
        val data =
            codec.parseJson(
                """{"fields":{"email":"NESTED-CANARY\u0000🙂","age":123456789012345678901234567890,"status":"open","discard":"DISCARD-CANARY"}}"""
                    .toByteArray(),
            ) as ObjectNode
        if (wildcard) {
            val fields = data["fields"] as ObjectNode
            val email = fields.remove("email")
            fields
                .putArray("items")
                .addObject()
                .set<com.fasterxml.jackson.databind.JsonNode>("email", email)
            fields.withArray("items").addObject().put("email", "SECOND-NESTED-SECRET")
        }
        val vectors = mutableListOf<Map<String, Any>>()
        try {
            client.createTable(
                stream,
                table,
                ColumnNameMapping(mapOf("fields" to "fields")),
                false,
            )
            val buffer =
                PostgresInsertBuffer(
                    table,
                    manager.getTableColumnNames(stream.tableSchema.columnSchema),
                    client,
                    config,
                    1,
                )
            try {
                val aggregate =
                    PostgresAggregate(buffer) { guard.consume(it, stream.mappedDescriptor) }
                for (proto in listOf(false, true)) {
                    val raw = raw(compiled, proto, data.deepCopy())
                    val io =
                        stage.apply(
                            DataFlowStageIO(raw = raw, partitionKey = PartitionKey("users")),
                        )
                    assertFalse(io.raw!!.asJsonRecord().toString().contains("NESTED-CANARY"))
                    aggregate.accept(io.munged!!)
                }
                val csv = Files.readString(buffer.csvFilePath!!)
                assertFalse(csv.contains("NESTED-CANARY"))
                assertTrue(csv.contains("DISCARD-CANARY"))
                aggregate.flush()
                val envelopes = StoredEncryptedFieldCodec(registry)
                ds.connection.use { connection ->
                    connection.createStatement().use { statement ->
                        statement
                            .executeQuery(
                                "SELECT ${if (rawMode) "_airbyte_data" else "fields"}, _airbyte_raw_id, _airbyte_encrypted_keyset FROM public.\"${table.name}\"",
                            )
                            .use { rows ->
                                var count = 0
                                while (rows.next()) {
                                    val reader =
                                        keysetReader(
                                            rows.getBytes(TinkFieldEncryptor.KEYSET_COLUMN),
                                        )
                                    count++
                                    val stored =
                                        if (rawMode)
                                            codec
                                                .parseJson(
                                                    rows.getString("_airbyte_data").toByteArray(),
                                                )["fields"]
                                        else codec.parseJson(rows.getString("fields").toByteArray())
                                    assertEquals("open", stored["status"].textValue())
                                    assertEquals("DISCARD-CANARY", stored["discard"].textValue())
                                    if (wildcard) {
                                        val secondContext =
                                            EncryptionContext(
                                                "dataset-v1",
                                                "users-v1",
                                                "email-v1",
                                                rows.getString("_airbyte_raw_id"),
                                                "/fields/items/1/email",
                                            )
                                        val second =
                                            envelopes.decodeJsonNode(
                                                stored.at("/items/1/email").textValue(),
                                                secondContext,
                                            )
                                        assertArrayEquals(
                                            codec.encode(
                                                "SECOND-NESTED-SECRET",
                                                LogicalType.STRING,
                                            ),
                                            gunzip(
                                                reader.decrypt(
                                                    second.tinkCiphertext.toByteArray(),
                                                    envelopes.associatedData(
                                                        second.header,
                                                        secondContext,
                                                    ),
                                                ),
                                            ),
                                        )
                                    }

                                    for ((name, type) in
                                        mapOf(
                                            (if (wildcard) "items/0/email" else "email") to
                                                LogicalType.STRING,
                                            "age" to LogicalType.INTEGER,
                                        )) {
                                        val context =
                                            EncryptionContext(
                                                "dataset-v1",
                                                "users-v1",
                                                "${if (name.startsWith("items/")) "email" else name}-v1",
                                                rows.getString("_airbyte_raw_id"),
                                                "/fields/$name",
                                            )
                                        val node = stored.at("/$name").textValue()
                                        val parsed = envelopes.decodeJsonNode(node, context)
                                        val payload =
                                            gunzip(
                                                reader.decrypt(
                                                    parsed.tinkCiphertext.toByteArray(),
                                                    envelopes.associatedData(
                                                        parsed.header,
                                                        context,
                                                    ),
                                                ),
                                            )
                                        assertArrayEquals(
                                            codec.encode(data.at("/fields/$name"), type),
                                            payload,
                                        )
                                        vectors.add(
                                            mapOf(
                                                "node" to node,
                                                "encrypted_keyset_base64" to
                                                    Base64.getEncoder()
                                                        .encodeToString(
                                                            rows.getBytes(
                                                                TinkFieldEncryptor.KEYSET_COLUMN,
                                                            ),
                                                        ),
                                                "type" to type.wireName,
                                                "payload_base64" to
                                                    Base64.getEncoder().encodeToString(payload),
                                                "context" to
                                                    mapOf(
                                                        "dataset_id" to context.datasetId,
                                                        "stream_id" to context.streamId,
                                                        "field_id" to context.fieldId,
                                                        "raw_id" to context.rawId,
                                                        "concrete_path" to context.concretePath!!,
                                                    ),
                                            ),
                                        )
                                    }
                                }
                                assertEquals(2, count)
                            }
                    }
                }
                Files.createDirectories(Path.of("build/codec"))
                Files.writeString(
                    Path.of(
                        if (wildcard)
                            "build/codec/tree-${if (rawMode) "raw" else "typed"}-postgres-vectors.json"
                        else if (rawMode) "build/codec/raw-nested-postgres-vectors.json"
                        else "build/codec/nested-postgres-vectors.json",
                    ),
                    Jsons.writeValueAsString(vectors),
                )
            } finally {
                buffer.close()
            }
        } finally {
            ds.connection.use { connection ->
                connection.createStatement().use {
                    it.execute("DROP TABLE IF EXISTS public.\"${table.name}\"")
                }
            }
        }
    }

    @Test
    fun `JSON and Protobuf source values survive secure parse CSV COPY JDBC and typed decrypt`() =
        runTest {
            verifyWholeColumns(false)
        }

    @Test
    fun `raw whole fields store envelope strings and retain JSON payload nulls`() = runTest {
        verifyWholeColumns(true)
    }

    private suspend fun verifyWholeColumns(rawMode: Boolean) {
        PostgresContainerHelper.start()
        val config =
            config()
                .copy(
                    host = PostgresContainerHelper.getHost(),
                    port = PostgresContainerHelper.getPort(),
                    database = PostgresContainerHelper.getDatabaseName(),
                    username = PostgresContainerHelper.getUsername(),
                    password = PostgresContainerHelper.getPassword(),
                    legacyRawTablesOnly = rawMode,
                )
        val ds =
            PGSimpleDataSource().apply {
                setURL("jdbc:postgresql://${config.host}:${config.port}/${config.database}")
                user = config.username
                password = config.password
            }
        val manager = PostgresColumnManager(config)
        val sql = PostgresDirectLoadSqlGenerator(manager, config)
        val client = PostgresAirbyteClient(ds, sql, manager, config, false)
        val table = TableName("public", "p7_" + UUID.randomUUID().toString().replace("-", ""))
        val compiled = compiled(table, rawMode)
        val stream = compiled.catalog.streams.single()
        var wraps = 0
        val testKek = AesGcmJce(ByteArray(32) { it.toByte() })
        val encryptOnlyKek =
            object : Aead {
                override fun encrypt(
                    plaintext: ByteArray,
                    associatedData: ByteArray,
                ): ByteArray {
                    wraps++
                    return testKek.encrypt(plaintext, associatedData)
                }

                override fun decrypt(
                    ciphertext: ByteArray,
                    associatedData: ByteArray,
                ): ByteArray = error("Writer must not decrypt")
            }
        val writer = TinkFieldEncryptor("gcp-v1", registry, encryptOnlyKek)
        val runtime = mockk<EncryptionRuntime>()
        coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers
            {
                writer.encryptAsync(secondArg(), thirdArg(), arg(3))
            }
        coEvery { runtime.encryptedKeyset(any(), any()) } answers { writer.encryptedKeyset }
        val guard = EncryptionRecordGuard()
        val stage = stage(compiled, runtime, guard, config)
        val envelopes = StoredEncryptedFieldCodec(registry)
        val output = mutableListOf<Map<String, Any>>()
        val store = EncryptionPlanStore().apply { install(compiled) }
        coEvery { runtime.preflight(compiled) } just Runs
        fun newWriter() =
            PostgresWriter(
                compiled.catalog,
                PostgresDirectLoadDatabaseInitialStatusGatherer(client, compiled.catalog),
                io.airbyte.cdk.load.write.StreamStateStore(),
                client,
                io.airbyte.cdk.load.table.DefaultTempTableNameGenerator(),
                config,
                store,
                runtime,
            )
        assertFalse(client.tableExists(table))
        try {
            // Model a failed attempt after table creation but before any COPY. A fresh writer
            // below must discover and reuse the empty table, then reuse it again with data.
            val interruptedWriter = newWriter()
            interruptedWriter.setup()
            val interruptedLoader = interruptedWriter.createStreamLoader(stream)
            interruptedLoader.start()
            interruptedLoader.teardown(completedSuccessfully = false)
            assertTrue(client.tableExists(table))
            val buffer =
                PostgresInsertBuffer(
                    table,
                    manager.getTableColumnNames(stream.tableSchema.columnSchema),
                    client,
                    config,
                    1,
                )
            val aggregate = PostgresAggregate(buffer) { guard.consume(it, stream.mappedDescriptor) }
            val identities = mutableListOf<String>()
            try {
                for (proto in listOf(false, true)) {
                    // Each pass starts a new writer against the same database table, without a
                    // deployment artifact. The second pass exercises upstream schema matching.
                    val writer = newWriter()
                    writer.setup()
                    val loader = writer.createStreamLoader(stream)
                    loader.start()
                    assertTrue(client.tableExists(table))
                    val raw = raw(compiled, proto)
                    identities.add(raw.airbyteRawId.toString())
                    val io =
                        stage.apply(
                            DataFlowStageIO(raw = raw, partitionKey = PartitionKey("users")),
                        )
                    val dto = io.munged!!
                    assertEquals(StringValue("clearvalue"), dto.fields["clear_text"])
                    assertEquals(NullValue, dto.fields["clear_bigint"])
                    assertEquals(StringValue("DISCARDED-CANARY"), dto.fields["discard"])
                    assertEquals(
                        StringValue(raw.airbyteRawId.toString()),
                        dto.fields["_airbyte_raw_id"],
                    )
                    assertEquals(
                        raw.serializedSizeBytes,
                        dto.sizeBytes,
                        "source-byte stats retain their existing meaning",
                    )
                    assertFalse(
                        io.raw!!.asJsonRecord().toString().contains("alice@example.test"),
                    )
                    aggregate.accept(dto)
                    assertThrows<ConfigErrorException> { aggregate.accept(dto) }
                    val csv = Files.readString(buffer.csvFilePath!!)
                    listOf(
                            "alice@example.test",
                            "SOURCE-MUST-STILL-ENCRYPT",
                            "json\\u0000canary",
                        )
                        .forEach { assertFalse(csv.contains(it)) }
                    aggregate.flush()
                    loader.teardown(completedSuccessfully = true)
                    ds.connection.use { connection ->
                        connection.createStatement().use { statement ->
                            statement
                                .executeQuery("SELECT COUNT(*) FROM public.\"${table.name}\"")
                                .use { rows ->
                                    assertTrue(rows.next())
                                    assertEquals(identities.size, rows.getInt(1))
                                }
                        }
                    }
                }
                assertEquals(1, wraps)
                ds.connection.use { connection ->
                    connection.createStatement().use { statement ->
                        statement
                            .executeQuery(
                                "SELECT * FROM public.\"${table.name}\" ORDER BY _airbyte_raw_id",
                            )
                            .use { rows ->
                                var count = 0
                                while (rows.next()) {
                                    val reader =
                                        keysetReader(
                                            rows.getBytes(TinkFieldEncryptor.KEYSET_COLUMN),
                                        )
                                    count++
                                    val rawId = rows.getString("_airbyte_raw_id")
                                    assertTrue(rawId in identities)
                                    val rawData =
                                        if (rawMode)
                                            codec.parseJson(
                                                rows.getString("_airbyte_data").toByteArray(),
                                            )
                                        else null
                                    if (rawMode) {
                                        assertEquals(7, rows.metaData.columnCount)
                                        assertEquals(
                                            "clearvalue",
                                            rawData!!["clear_text"].textValue(),
                                        )
                                        assertEquals(
                                            "DISCARDED-CANARY",
                                            rawData["discard"].textValue(),
                                        )
                                        assertFalse(rawData.has("clear_bigint"))
                                        assertFalse(rawData.has("optional"))
                                        assertFalse(rawData.has("missing"))
                                        assertFalse(rawData.has("_airbyte_raw_id"))
                                    }
                                    for ((name, type) in protected) {
                                        val bytes =
                                            if (rawMode)
                                                rawData!![name]
                                                    ?.textValue()
                                                    ?.removePrefix("enc:v2:")
                                                    ?.let { Base64.getDecoder().decode(it) }
                                            else rows.getBytes(name)
                                        if (name in setOf("optional", "missing")) {
                                            assertNull(bytes)
                                            continue
                                        }
                                        val context =
                                            EncryptionContext(
                                                "dataset-v1",
                                                "users-v1",
                                                "$name-v1",
                                                rawId,
                                                if (rawMode) "/$name" else null,
                                            )
                                        val parsed = envelopes.decode(bytes!!, context)
                                        val payload =
                                            gunzip(
                                                reader.decrypt(
                                                    parsed.tinkCiphertext.toByteArray(),
                                                    envelopes.associatedData(
                                                        parsed.header,
                                                        context,
                                                    ),
                                                ),
                                            )
                                        assertArrayEquals(
                                            codec.encode(data[name], type),
                                            payload,
                                        )
                                        output.add(
                                            mapOf(
                                                "name" to "$count-$name",
                                                "encrypted_keyset_base64" to
                                                    Base64.getEncoder()
                                                        .encodeToString(
                                                            rows.getBytes(
                                                                TinkFieldEncryptor.KEYSET_COLUMN,
                                                            ),
                                                        ),
                                                "type" to type.wireName,
                                                "context" to
                                                    mapOf(
                                                        "dataset_id" to context.datasetId,
                                                        "stream_id" to context.streamId,
                                                        "field_id" to context.fieldId,
                                                        "raw_id" to context.rawId,
                                                    ) +
                                                        if (rawMode)
                                                            mapOf("concrete_path" to "/$name")
                                                        else emptyMap(),
                                                "envelope_base64" to
                                                    Base64.getEncoder().encodeToString(bytes),
                                                "payload_base64" to
                                                    Base64.getEncoder().encodeToString(payload),
                                            ),
                                        )
                                    }
                                    if (!rawMode)
                                        assertEquals("DISCARDED-CANARY", rows.getString("discard"))
                                }
                                assertEquals(2, count)
                            }
                    }
                }
                Files.createDirectories(Path.of("build/codec"))
                Jsons.writeValueAsString(output).let {
                    Files.writeString(
                        Path.of(
                            if (rawMode) "build/codec/raw-whole-postgres-vectors.json"
                            else "build/codec/secure-parse-postgres-vectors.json",
                        ),
                        it,
                    )
                }
            } finally {
                buffer.close()
            }
        } finally {
            client.dropTable(table)
        }
    }

    @Test
    fun `typed overwrite preserves encrypted rows across failure retry and empty input`() = runTest {
        verifyOverwrite(false)
    }

    @Test
    fun `raw overwrite preserves encrypted rows across failure retry and empty input`() = runTest {
        verifyOverwrite(true)
    }

    private suspend fun verifyOverwrite(rawMode: Boolean) {
        // Real writer, secure parse and upstream overwrite lifecycle; synthetic local KEK only.
        PostgresContainerHelper.start()
        val config = config().copy(
            host = PostgresContainerHelper.getHost(),
            port = PostgresContainerHelper.getPort(),
            database = PostgresContainerHelper.getDatabaseName(),
            username = PostgresContainerHelper.getUsername(),
            password = PostgresContainerHelper.getPassword(),
            legacyRawTablesOnly = rawMode,
        )
        val ds = PGSimpleDataSource().apply {
            setURL("jdbc:postgresql://${config.host}:${config.port}/${config.database}")
            user = config.username
            password = config.password
        }
        val manager = PostgresColumnManager(config)
        val client = PostgresAirbyteClient(
            ds, PostgresDirectLoadSqlGenerator(manager, config), manager, config, false,
        )
        val table = TableName("public", "overwrite_probe_" + UUID.randomUUID().toString().replace("-", ""))
        val temp = io.airbyte.cdk.load.table.DefaultTempTableNameGenerator().generate(table)
        val base = compiled(table, rawMode)
        val original = base.catalog.streams.single()
        fun generation(id: Long) = base.copy(
            catalog = DestinationCatalog(listOf(original.copy(generationId = id, minimumGenerationId = id, tableSchema = original.tableSchema.copy(importType = Append, tableNames = original.tableSchema.tableNames.copy(tempTableName = temp))))),
        )
        EncryptionRuntime.validateSupported(generation(1))
        suspend fun load(generation: Long, text: String?, success: Boolean) {
            val compiled = generation(generation)
            val stream = compiled.catalog.streams.single()
            val state = io.airbyte.cdk.load.write.StreamStateStore<io.airbyte.cdk.load.table.directload.DirectLoadTableExecutionConfig>()
            val encryptor = TinkFieldEncryptor("gcp-v1", registry, AesGcmJce(ByteArray(32) { it.toByte() }))
            val runtime = mockk<EncryptionRuntime>()
            coEvery { runtime.preflight(compiled) } just Runs
            coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers {
                encryptor.encryptAsync(secondArg(), thirdArg(), arg(3))
            }
            coEvery { runtime.encryptedKeyset(any(), any()) } answers { encryptor.encryptedKeyset }
            val writer = PostgresWriter(
                compiled.catalog,
                PostgresDirectLoadDatabaseInitialStatusGatherer(client, compiled.catalog),
                state, client, io.airbyte.cdk.load.table.DefaultTempTableNameGenerator(),
                config, EncryptionPlanStore().apply { install(compiled) }, runtime,
            )
            writer.setup()
            val loader = writer.createStreamLoader(stream)
            assertInstanceOf(io.airbyte.cdk.load.table.directload.DirectLoadTableAppendTruncateStreamLoader::class.java, loader)
            loader.start()
            if (text != null) {
                val guard = EncryptionRecordGuard()
                val input = data.deepCopy().put("email", text)
                val record = raw(compiled, false, input)
                val parsed = stage(compiled, runtime, guard, config).apply(
                    DataFlowStageIO(raw = record, partitionKey = PartitionKey("users")),
                ).munged!!
                val buffer = PostgresInsertBuffer(
                    state.get(stream.mappedDescriptor)!!.tableName,
                    manager.getTableColumnNames(stream.tableSchema.columnSchema), client, config, 1,
                )
                try {
                    val aggregate = PostgresAggregate(buffer) { guard.consume(it, stream.mappedDescriptor) }
                    aggregate.accept(parsed)
                    aggregate.flush()
                } finally { buffer.close() }
            }
            loader.teardown(completedSuccessfully = success)
        }
        fun verify(value: String?, generation: Long) {
            ds.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT * FROM public.\"${table.name}\"").use { rows ->
                        if (value == null) { assertFalse(rows.next()); return }
                        assertTrue(rows.next())
                        assertEquals(generation, rows.getLong("_airbyte_generation_id"))
                        val reader = keysetReader(rows.getBytes(TinkFieldEncryptor.KEYSET_COLUMN))
                        val context = EncryptionContext("dataset-v1", "users-v1", "email-v1", rows.getString("_airbyte_raw_id"), if (rawMode) "/email" else null)
                        val envelopes = StoredEncryptedFieldCodec(registry)
                        val bytes = if (rawMode) {
                            val node = codec.parseJson(rows.getString("_airbyte_data").toByteArray())["email"].textValue()
                            Base64.getDecoder().decode(node.removePrefix("enc:v2:"))
                        } else rows.getBytes("email")
                        val envelope = envelopes.decode(bytes, context)
                        val plaintext = gunzip(reader.decrypt(envelope.tinkCiphertext.toByteArray(), envelopes.associatedData(envelope.header, context)))
                        assertArrayEquals(codec.encode(com.fasterxml.jackson.databind.node.TextNode.valueOf(value), LogicalType.STRING), plaintext)
                        assertFalse(rows.next(), "Overwrite must replace the old generation, not append it")
                    }
                }
            }
        }
        try {
            load(1, "old-generation", true)
            verify("old-generation", 1)
            load(2, "replacement-generation", false)
            verify("old-generation", 1)
            assertTrue(client.tableExists(temp))
            // Resume a completed COPY after failure, without replaying the source record.
            load(2, null, true)
            verify("replacement-generation", 2)
            assertFalse(client.tableExists(temp))
            load(3, "another-process-keyset", true)
            verify("another-process-keyset", 3)
            load(4, null, true)
            verify(null, 4)
        } finally {
            client.dropTable(temp)
            client.dropTable(table)
        }
    }


    @Test
    fun `pipeline exception skips stream teardown in actual destination lifecycle`() {
        val catalog = compiled(TableName("public", "not_created")).catalog
        val writer = mockk<io.airbyte.cdk.load.write.DestinationWriter>()
        val loader = mockk<io.airbyte.cdk.load.write.StreamLoader>()
        val runner = mockk<io.airbyte.cdk.load.dataflow.pipeline.PipelineRunner>()
        coEvery { writer.setup() } just Runs
        every { writer.createStreamLoader(any()) } returns loader
        coEvery { loader.start() } just Runs
        coEvery { runner.run() } throws java.sql.SQLException("Synthetic pipeline failure")
        val lifecycle = io.airbyte.cdk.load.dataflow.DestinationLifecycle(
            writer, catalog, runner, mockk(), Dispatchers.Unconfined, Dispatchers.Unconfined,
        )
        assertThrows<java.sql.SQLException> { lifecycle.run() }
        coVerify(exactly = 0) { loader.teardown(any()) }
        coVerify(exactly = 0) { writer.teardown() }
    }

    @Test
    fun `incremental dedup keeps ciphertext keyset and raw id together`() = runTest {
        verifyDedupProbe(false)
    }

    @Test
    fun `overwrite dedup keeps ciphertext keyset and raw id together`() = runTest {
        verifyDedupProbe(true)
    }

    private suspend fun verifyDedupProbe(overwrite: Boolean) {
        PostgresContainerHelper.start()
        val config = config().copy(
            host = PostgresContainerHelper.getHost(), port = PostgresContainerHelper.getPort(),
            database = PostgresContainerHelper.getDatabaseName(),
            username = PostgresContainerHelper.getUsername(), password = PostgresContainerHelper.getPassword(),
        )
        val ds = PGSimpleDataSource().apply {
            setURL("jdbc:postgresql://${config.host}:${config.port}/${config.database}")
            user = config.username; password = config.password
        }
        val manager = PostgresColumnManager(config)
        val client = PostgresAirbyteClient(ds, PostgresDirectLoadSqlGenerator(manager, config), manager, config, false)
        val table = TableName("public", "dedup_probe_" + UUID.randomUUID().toString().replace("-", ""))
        val generator = io.airbyte.cdk.load.table.DefaultTempTableNameGenerator()
        val temp = generator.generate(table)
        val tempTemp = generator.generate(temp)
        val original = compiled(table).catalog.streams.single()
        fun catalog(generation: Long): CompiledEncryptionCatalog {
            val source = original.copy(
                generationId = generation, minimumGenerationId = if (overwrite) generation else 0,
                tableSchema = original.tableSchema.copy(
                    importType = Dedupe(listOf(listOf("id")), listOf("clear_bigint")),
                    tableNames = original.tableSchema.tableNames.copy(tempTableName = temp),
                    columnSchema = original.tableSchema.columnSchema.copy(
                        finalSchema = original.tableSchema.columnSchema.finalSchema - TinkFieldEncryptor.KEYSET_COLUMN,
                    ),
                ),
            )
            return SecurePostgresCatalogFactory().compile(DestinationCatalog(listOf(source)), settings, registry)
        }
        EncryptionRuntime.validateSupported(catalog(1))
        val keysets = mutableListOf<ByteArray>()
        suspend fun load(generation: Long, records: List<Triple<Long, Long?, String>>, success: Boolean = true) {
            val compiled = catalog(generation)
            val stream = compiled.catalog.streams.single()
            val state = io.airbyte.cdk.load.write.StreamStateStore<io.airbyte.cdk.load.table.directload.DirectLoadTableExecutionConfig>()
            val encryptor = TinkFieldEncryptor("gcp-v1", registry, AesGcmJce(ByteArray(32) { it.toByte() }))
            val runtime = mockk<EncryptionRuntime>()
            coEvery { runtime.preflight(compiled) } just Runs
            coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers {
                encryptor.encryptAsync(secondArg(), thirdArg(), arg(3))
            }
            coEvery { runtime.encryptedKeyset(any(), any()) } answers { encryptor.encryptedKeyset }
            val writer = PostgresWriter(
                compiled.catalog, PostgresDirectLoadDatabaseInitialStatusGatherer(client, compiled.catalog),
                state, client, generator, config, EncryptionPlanStore().apply { install(compiled) }, runtime,
            )
            writer.setup()
            val loader = writer.createStreamLoader(stream)
            if (overwrite) assertInstanceOf(io.airbyte.cdk.load.table.directload.DirectLoadTableDedupTruncateStreamLoader::class.java, loader)
            else assertInstanceOf(io.airbyte.cdk.load.table.directload.DirectLoadTableDedupStreamLoader::class.java, loader)
            loader.start()
            val guard = EncryptionRecordGuard()
            val parse = stage(compiled, runtime, guard, config)
            val buffer = PostgresInsertBuffer(state.get(stream.mappedDescriptor)!!.tableName, manager.getTableColumnNames(stream.tableSchema.columnSchema), client, config, 1)
            try {
                val aggregate = PostgresAggregate(buffer) { guard.consume(it, stream.mappedDescriptor) }
                for ((index, values) in records.withIndex()) {
                    val (id, cursor, text) = values
                    val node = data.deepCopy().put("id", id).put("email", text)
                    if (cursor == null) node.putNull("clear_bigint") else node.put("clear_bigint", cursor)
                    val record = raw(compiled, false, node)
                    (record.rawData as DestinationRecordJsonSource).source.record.emittedAt = 1724438400000L + generation * 100 + index
                    aggregate.accept(parse.apply(DataFlowStageIO(raw = record, partitionKey = PartitionKey("users"))).munged!!)
                }
                aggregate.flush()
            } finally { buffer.close() }
            if (records.isNotEmpty()) keysets.add(encryptor.encryptedKeyset)
            loader.teardown(completedSuccessfully = success)
        }
        fun verify(expected: Map<Long, String>): Map<Long, ByteArray> {
            val found = mutableMapOf<Long, String>()
            val rowKeysets = mutableMapOf<Long, ByteArray>()
            ds.connection.use { c -> c.createStatement().use { st ->
                st.executeQuery("SELECT * FROM public.\"${table.name}\" ORDER BY id").use { rows ->
                    while (rows.next()) {
                        val id = rows.getLong("id")
                        assertFalse(found.containsKey(id), "Dedup must retain one row per PK")
                        val keyset = rows.getBytes(TinkFieldEncryptor.KEYSET_COLUMN)
                        rowKeysets[id] = keyset
                        val context = EncryptionContext("dataset-v1", "users-v1", "email-v1", rows.getString("_airbyte_raw_id"))
                        val envelopes = StoredEncryptedFieldCodec(registry)
                        val parsed = envelopes.decode(rows.getBytes("email"), context)
                        val plain = gunzip(keysetReader(keyset).decrypt(parsed.tinkCiphertext.toByteArray(), envelopes.associatedData(parsed.header, context)))
                        val value = expected[id] ?: error("Unexpected PK")
                        assertArrayEquals(codec.encode(com.fasterxml.jackson.databind.node.TextNode.valueOf(value), LogicalType.STRING), plain)
                        found[id] = value
                    }
                }
            } }
            assertEquals(expected, found)
            return rowKeysets
        }
        try {
            load(1, listOf(Triple(1, 1, "old"), Triple(1, 2, "winner"), Triple(1, 2, "tie-winner"), Triple(2, null, "null-old"), Triple(2, null, "null-cursor")))
            verify(mapOf(1L to "tie-winner", 2L to "null-cursor"))
            load(2, listOf(Triple(1, 1, "stale"), Triple(1, 3, "new-keyset"), Triple(3, 1, "new-pk")))
            var expected = if (overwrite) mapOf(1L to "new-keyset", 3L to "new-pk")
                else mapOf(1L to "new-keyset", 2L to "null-cursor", 3L to "new-pk")
            val rowKeys = verify(expected)
            assertArrayEquals(keysets[1], rowKeys[1])
            if (!overwrite) assertArrayEquals(keysets[0], rowKeys[2])
            assertFalse(client.tableExists(temp))
            if (!overwrite) {
                load(3, listOf(Triple(1, 3, "later-extracted"), Triple(2, 1, "nonnull-cursor"), Triple(3, null, "stale-null")))
                expected = mapOf(1L to "later-extracted", 2L to "nonnull-cursor", 3L to "new-pk")
                verify(expected)
            }
            // Characterize failure teardown. The upstream incremental loader currently upserts
            // even when completedSuccessfully=false. Checkpoint recovery was verified with
            // a real Airbyte upsert failure: durable temp is retried after the source advances.
            load(if (overwrite) 3 else 4, listOf(Triple(1, 4, "failed-attempt")), success = false)
            if (overwrite) {
                verify(expected)
                assertTrue(client.tableExists(temp))
                load(3, emptyList(), success = true)
                verify(mapOf(1L to "failed-attempt"))
                load(4, emptyList(), success = true)
                verify(emptyMap())
            } else {
                verify(expected + (1L to "failed-attempt"))
                assertFalse(client.tableExists(temp))
            }
        } finally {
            client.dropTable(tempTemp); client.dropTable(temp); client.dropTable(table)
        }
    }

    @Test
    fun `typed append replay recovers before COPY and retains duplicates after uncertain commit`() =
        runTest {
            verifyAppendReplay(rawMode = false)
        }

    @Test
    fun `raw append replay recovers before COPY and retains duplicates after uncertain commit`() =
        runTest {
            verifyAppendReplay(rawMode = true)
        }

    private suspend fun verifyAppendReplay(rawMode: Boolean) {
        PostgresContainerHelper.start()
        val configuration =
            config()
                .copy(
                    host = PostgresContainerHelper.getHost(),
                    port = PostgresContainerHelper.getPort(),
                    database = PostgresContainerHelper.getDatabaseName(),
                    username = PostgresContainerHelper.getUsername(),
                    password = PostgresContainerHelper.getPassword(),
                    legacyRawTablesOnly = rawMode,
                )
        val ds =
            PGSimpleDataSource().apply {
                setURL(
                    "jdbc:postgresql://${configuration.host}:${configuration.port}/${configuration.database}",
                )
                user = configuration.username
                password = configuration.password
            }
        val manager = PostgresColumnManager(configuration)
        val client =
            PostgresAirbyteClient(
                ds,
                PostgresDirectLoadSqlGenerator(manager, configuration),
                manager,
                configuration,
                false,
            )
        for (proto in listOf(false, true)) {
            for (committedBeforeFailure in listOf(false, true)) {
                val table =
                    TableName("public", "replay_" + UUID.randomUUID().toString().replace("-", ""))
                val compiled = compiled(table, rawMode)
                val stream = compiled.catalog.streams.single()
                val identities = mutableListOf<String>()
                try {
                    client.createTable(
                        stream,
                        table,
                        ColumnNameMapping(stream.tableSchema.columnSchema.inputToFinalColumnNames),
                        false,
                    )
                    // Each attempt has fresh parse/guard/aggregate/state instances, like a replay.
                    // Failure after real COPY models a lost completion signal, not an OS process
                    // kill.
                    for (fail in listOf(true, false)) {
                        val writer =
                            TinkFieldEncryptor(
                                "gcp-v1",
                                registry,
                                AesGcmJce(ByteArray(32) { it.toByte() }),
                            )
                        val runtime = mockk<EncryptionRuntime>()
                        coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers
                            {
                                writer.encryptAsync(secondArg(), thirdArg(), arg(3))
                            }
                        coEvery { runtime.encryptedKeyset(any(), any()) } answers
                            {
                                writer.encryptedKeyset
                            }
                        val guard = EncryptionRecordGuard()
                        val histogram = mockk<StateHistogramStore>(relaxed = true)
                        val stats = mockk<CommittedStatsStore>(relaxed = true)
                        val copyClient = mockk<PostgresAirbyteClient>()
                        every { copyClient.copyFromCsv(any(), any()) } answers
                            {
                                if (!fail || committedBeforeFailure) {
                                    client.copyFromCsv(firstArg(), secondArg())
                                }
                                if (fail)
                                    throw java.sql.SQLException("Synthetic COPY completion failure")
                            }
                        val buffer =
                            PostgresInsertBuffer(
                                table,
                                manager.getTableColumnNames(stream.tableSchema.columnSchema),
                                copyClient,
                                configuration,
                                1,
                            )
                        val factory = mockk<AggregateFactory>()
                        every { factory.create(any()) } returns
                            PostgresAggregate(buffer) { guard.consume(it, stream.mappedDescriptor) }
                        val publishing = AggregatePublishingConfig(maxRecordsPerAgg = 1)
                        val store = AggregateStore(factory, publishing)
                        val raw = raw(compiled, proto)
                        if (!fail || committedBeforeFailure)
                            identities.add(raw.airbyteRawId.toString())
                        val pipeline =
                            DataFlowPipeline(
                                flowOf(
                                    DataFlowStageIO(
                                        raw = raw,
                                        partitionKey = PartitionKey("users"),
                                    ),
                                ),
                                stage(compiled, runtime, guard, configuration),
                                AggregateStage(store),
                                FlushStage(),
                                StateStage(histogram, stats),
                                PipelineCompletionHandler(
                                    store,
                                    histogram,
                                    stats,
                                    Dispatchers.Unconfined,
                                ),
                                publishing,
                                Dispatchers.Unconfined,
                                Dispatchers.Unconfined,
                            )
                        try {
                            if (fail) {
                                assertThrows<java.sql.SQLException> { pipeline.run() }
                                verify(exactly = 0) { histogram.acceptFlushedCounts(any()) }
                                verify(exactly = 0) { stats.acceptStats(any(), any(), any()) }
                            } else {
                                pipeline.run()
                                verify(exactly = 1) { histogram.acceptFlushedCounts(any()) }
                                verify(exactly = 1) { stats.acceptStats(any(), any(), any()) }
                            }
                            assertNull(buffer.csvFilePath)
                            // Check actual committed rows at both boundaries, including failed
                            // attempts.
                            ds.connection.use { connection ->
                                connection.createStatement().use { statement ->
                                    statement
                                        .executeQuery(
                                            "SELECT count(*) FROM public.\"${table.name}\"",
                                        )
                                        .use { rows ->
                                            assertTrue(rows.next())
                                            assertEquals(identities.size, rows.getInt(1))
                                        }
                                }
                            }
                        } finally {
                            buffer.close()
                        }
                    }
                    val envelopes = StoredEncryptedFieldCodec(registry)
                    val ciphertexts = mutableSetOf<String>()
                    val storedIds = mutableSetOf<String>()
                    ds.connection.use { connection ->
                        connection.createStatement().use { statement ->
                            statement.executeQuery("SELECT * FROM public.\"${table.name}\"").use {
                                rows ->
                                while (rows.next()) {
                                    val reader =
                                        keysetReader(
                                            rows.getBytes(TinkFieldEncryptor.KEYSET_COLUMN),
                                        )
                                    val rawId = rows.getString("_airbyte_raw_id")
                                    assertTrue(storedIds.add(rawId))
                                    val rawData =
                                        if (rawMode)
                                            codec.parseJson(
                                                rows.getString("_airbyte_data").toByteArray(),
                                            )
                                        else null
                                    assertEquals(
                                        35,
                                        if (rawMode) rawData!!["id"].intValue()
                                        else rows.getInt("id"),
                                    )
                                    for ((name, type) in
                                        protected.filterKeys {
                                            it !in setOf("optional", "missing")
                                        }) {
                                        val bytes =
                                            if (rawMode)
                                                Base64.getDecoder()
                                                    .decode(
                                                        rawData!![name]
                                                            .textValue()
                                                            .removePrefix("enc:v2:"),
                                                    )
                                            else rows.getBytes(name)
                                        val context =
                                            EncryptionContext(
                                                "dataset-v1",
                                                "users-v1",
                                                "$name-v1",
                                                rawId,
                                                if (rawMode) "/$name" else null,
                                            )
                                        val envelope = envelopes.decode(bytes, context)
                                        assertArrayEquals(
                                            codec.encode(data[name], type),
                                            gunzip(
                                                reader.decrypt(
                                                    envelope.tinkCiphertext.toByteArray(),
                                                    envelopes.associatedData(
                                                        envelope.header,
                                                        context,
                                                    ),
                                                ),
                                            ),
                                        )
                                        if (name == "email")
                                            assertTrue(
                                                ciphertexts.add(
                                                    Base64.getEncoder().encodeToString(bytes),
                                                ),
                                            )
                                    }
                                }
                            }
                        }
                    }
                    assertEquals(identities.toSet(), storedIds)
                    assertEquals(if (committedBeforeFailure) 2 else 1, ciphertexts.size)
                } finally {
                    client.dropTable(table)
                }
            }
        }
    }

    @Test
    fun `unknown input and wrong type fail before KMS and crypto failure cannot issue a record`() =
        runTest {
            val compiled = compiled(TableName("public", "not_created"))
            val runtime = mockk<EncryptionRuntime>()
            val guard = EncryptionRecordGuard()
            val stage = stage(compiled, runtime, guard)
            for (node in
                listOf(
                    data.deepCopy().put("new_pii", "PRIVATE-CANARY"),
                    data.deepCopy().put("age", "PRIVATE-CANARY"),
                    data.deepCopy().also { it.remove("id") },
                )) {
                val error =
                    assertThrows<ConfigErrorException> {
                        stage.apply(
                            DataFlowStageIO(
                                raw = raw(compiled, false, node),
                                partitionKey = PartitionKey("users"),
                            ),
                        )
                    }
                assertFalse(error.message!!.contains("PRIVATE-CANARY"))
            }
            coVerify(exactly = 0) { runtime.encrypt(any(), any(), any(), any()) }
            val source = raw(compiled, true)
            val proto = (source.rawData as DestinationRecordProtobufSource).source
            val index =
                source.stream.airbyteValueProxyFieldAccessors.single { it.name == "age" }.index
            val wrong =
                proto
                    .toBuilder()
                    .setRecord(
                        proto.record
                            .toBuilder()
                            .setData(
                                index,
                                io.airbyte.protocol.protobuf.AirbyteRecordMessage
                                    .AirbyteValueProtobuf
                                    .newBuilder()
                                    .setString("PRIVATE-CANARY")
                                    .build(),
                            ),
                    )
                    .build()
            assertThrows<ConfigErrorException> {
                stage.apply(
                    DataFlowStageIO(
                        raw = source.copy(rawData = DestinationRecordProtobufSource(wrong)),
                        partitionKey = PartitionKey("users"),
                    ),
                )
            }
            val extra =
                proto
                    .toBuilder()
                    .setRecord(
                        proto.record
                            .toBuilder()
                            .addData(
                                io.airbyte.protocol.protobuf.AirbyteRecordMessage
                                    .AirbyteValueProtobuf
                                    .newBuilder()
                                    .setString("PRIVATE-CANARY")
                                    .build(),
                            ),
                    )
                    .build()
            assertThrows<ConfigErrorException> {
                stage.apply(
                    DataFlowStageIO(
                        raw = source.copy(rawData = DestinationRecordProtobufSource(extra)),
                        partitionKey = PartitionKey("users"),
                    ),
                )
            }
            coVerify(exactly = 0) { runtime.encrypt(any(), any(), any(), any()) }
            coEvery { runtime.encrypt(any(), any(), any(), any()) } throws
                FieldEncryptionException("PERMISSION_DENIED")
            val io =
                DataFlowStageIO(raw = raw(compiled, false), partitionKey = PartitionKey("users"))
            assertThrows<FieldEncryptionException> { stage.apply(io) }
            assertNull(io.munged)
            val forged =
                RecordDTO(
                    mapOf("email" to StringValue("enc:v2:forged")),
                    PartitionKey("users"),
                    1,
                    0,
                )
            assertThrows<ConfigErrorException> {
                guard.consume(forged, compiled.catalog.streams.single().mappedDescriptor)
            }
        }

    @Test
    fun `crypto and COPY failures cannot advance flushed-state histogram in the actual CDK pipeline`() =
        runTest {
            val compiled = compiled(TableName("public", "not_created"))
            val runtime = mockk<EncryptionRuntime>()
            val guard = EncryptionRecordGuard()
            val stage = stage(compiled, runtime, guard)
            val histogram = mockk<StateHistogramStore>(relaxed = true)
            val stats = mockk<CommittedStatsStore>(relaxed = true)
            val client = mockk<PostgresAirbyteClient>()
            val buffer =
                PostgresInsertBuffer(
                    compiled.catalog.streams.single().tableSchema.tableNames.finalTableName!!,
                    PostgresColumnManager(config())
                        .getTableColumnNames(
                            compiled.catalog.streams.single().tableSchema.columnSchema,
                        ),
                    client,
                    config(),
                    1,
                )
            val factory = mockk<AggregateFactory>()
            every { factory.create(any()) } returns
                PostgresAggregate(buffer) {
                    guard.consume(it, compiled.catalog.streams.single().mappedDescriptor)
                }
            val publishing = AggregatePublishingConfig(maxRecordsPerAgg = 1)
            suspend fun runPipeline() {
                val store = AggregateStore(factory, publishing)
                DataFlowPipeline(
                        flowOf(
                            DataFlowStageIO(
                                raw = raw(compiled, false),
                                partitionKey = PartitionKey("users"),
                            ),
                        ),
                        stage,
                        AggregateStage(store),
                        FlushStage(),
                        StateStage(histogram, stats),
                        PipelineCompletionHandler(store, histogram, stats, Dispatchers.Unconfined),
                        publishing,
                        Dispatchers.Unconfined,
                        Dispatchers.Unconfined,
                    )
                    .run()
            }
            coEvery { runtime.encrypt(any(), any(), any(), any()) } throws
                FieldEncryptionException("PERMISSION_DENIED")
            assertThrows<FieldEncryptionException> { runPipeline() }
            verify(exactly = 0) { factory.create(any()) }
            val writer =
                TinkFieldEncryptor("gcp-v1", registry, AesGcmJce(ByteArray(32) { it.toByte() }))
            coEvery { runtime.encrypt(any(), any(), any(), any()) } coAnswers
                {
                    writer.encryptAsync(secondArg(), thirdArg(), arg(3))
                }
            coEvery { runtime.encryptedKeyset(any(), any()) } answers { writer.encryptedKeyset }
            every { client.copyFromCsv(any(), any()) } throws
                java.sql.SQLException("Synthetic COPY failure")
            try {
                assertThrows<java.sql.SQLException> { runPipeline() }
                assertNull(buffer.csvFilePath)
                verify(exactly = 0) { histogram.acceptFlushedCounts(any()) }
                verify(exactly = 0) { stats.acceptStats(any(), any(), any()) }
            } finally {
                buffer.close()
            }
        }
}
