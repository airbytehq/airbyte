/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.read

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ClockFactory
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.EmptyInputState
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.command.SourceConfiguration
import io.airbyte.cdk.data.CdcOffsetDateTimeCodec
import io.airbyte.cdk.data.IntCodec
import io.airbyte.cdk.data.LongCodec
import io.airbyte.cdk.data.NullCodec
import io.airbyte.cdk.data.TextCodec
import io.airbyte.cdk.discover.CdcIntegerMetaFieldType
import io.airbyte.cdk.discover.CdcStringMetaFieldType
import io.airbyte.cdk.discover.CommonMetaField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.FieldType
import io.airbyte.cdk.discover.IntFieldType
import io.airbyte.cdk.discover.MetaField
import io.airbyte.cdk.discover.MetaFieldDecorator
import io.airbyte.cdk.discover.MetadataQuerier
import io.airbyte.cdk.discover.StringFieldType
import io.airbyte.cdk.fakesource.CdcCursor
import io.airbyte.cdk.fakesource.CursorConfiguration
import io.airbyte.cdk.fakesource.FakeSourceConfiguration
import io.airbyte.cdk.fakesource.UserDefinedCursor
import io.airbyte.cdk.output.BufferingCatalogValidationFailureHandler
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.CatalogValidationFailure
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.sockets.FieldValueEncoder
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.output.sockets.SocketJsonOutputConsumer
import io.airbyte.cdk.output.sockets.SocketProtobufOutputConsumer
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.ConfiguredAirbyteStream
import io.airbyte.protocol.models.v0.DestinationSyncMode
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.models.v0.SyncMode
import io.airbyte.protocol.protobuf.AirbyteMessage.AirbyteMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteRecordMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf
import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests what a source without a [Global] feed emits for the meta columns listed in the configured
 * catalog, on every data channel. The streams go through [StateManagerFactory] so that the
 * configured catalog is the only input.
 *
 * Protobuf records are read back as the destination reads them (`airbyteValueProxyFieldAccessors`
 * in the load CDK's `DestinationStream`): the catalog's columns sorted by name, each one taking the
 * value at its own position.
 */
class PerStreamMetaFieldsTest {

    enum class Channel(val medium: DataChannelMedium, val format: DataChannelFormat) {
        STDIO_JSON(DataChannelMedium.STDIO, DataChannelFormat.JSONL),
        SOCKET_JSON(DataChannelMedium.SOCKET, DataChannelFormat.JSONL),
        SOCKET_PROTOBUF(DataChannelMedium.SOCKET, DataChannelFormat.PROTOBUF),
    }

    // Case a: incremental on the source-defined cursor, whether or not cursor_field names it.

    @Test fun testIncrementalStdioJson() = testIncremental(Channel.STDIO_JSON)

    @Test fun testIncrementalSocketJson() = testIncremental(Channel.SOCKET_JSON)

    @Test fun testIncrementalSocketProtobuf() = testIncremental(Channel.SOCKET_PROTOBUF)

    private fun testIncremental(channel: Channel) {
        for (cursor in listOf(CURSOR, null)) {
            assertEquals(
                INCREMENTAL_ROWS,
                read(
                    channel,
                    configuredStream(META_COLUMNS, SyncMode.INCREMENTAL, cursor),
                    *incrementalPayloads(),
                ),
                "cursor_field: $cursor",
            )
        }
    }

    private fun incrementalPayloads(): Array<NativeRecordPayload> =
        arrayOf(
            snapshotRow(1, 10, "foo"),
            changeRow(2, null, null, version = 101L, isDelete = true),
            mutableMapOf(
                "ID" to FieldValueEncoder(3, IntCodec),
                "amount" to FieldValueEncoder(30, IntCodec),
            ),
            changeRow(4, 40, "bar", version = 102L, isDelete = false),
        )

    /** The changes of a record have the name of the column, unlike its value in protobuf. */
    @Test
    fun testRecordsWithChanges() {
        val changes: Map<EmittedField, FieldValueChange> =
            mapOf(
                EmittedField("note", StringFieldType) to
                    FieldValueChange.DESERIALIZATION_FAILURE_TOTAL,
            )
        // Every other one, because the message is reused from one record to the next.
        val expected: List<Map<String, Any?>> = INCREMENTAL_ROWS.mapIndexed { i, row ->
            if (i % 2 == 0) row else row + ("changes" to "note NULLED")
        }
        for (channel in Channel.entries) {
            assertEquals(
                expected,
                read(
                    channel,
                    configuredStream(META_COLUMNS, SyncMode.INCREMENTAL, CURSOR),
                    *incrementalPayloads(),
                    changesOf = { i -> changes.takeIf { i % 2 == 1 } },
                ),
                "$channel",
            )
        }
    }

    // Case b: full refresh of the same table.

    @Test
    fun testFullRefreshStdioJson() {
        // Records carry their field names, and the meta columns have never been part of them.
        assertEquals(
            listOf(row(1, 10, "foo")),
            read(
                Channel.STDIO_JSON,
                configuredStream(META_COLUMNS, SyncMode.FULL_REFRESH, cursor = null),
                snapshotRow(1, 10, "foo"),
            ),
        )
    }

    @Test fun testFullRefreshSocketJson() = testFullRefreshSocket(Channel.SOCKET_JSON)

    @Test fun testFullRefreshSocketProtobuf() = testFullRefreshSocket(Channel.SOCKET_PROTOBUF)

    private fun testFullRefreshSocket(channel: Channel) {
        assertEquals(
            listOf(row(1, 10, "foo", cursor = null, deletedAt = null, updatedAt = null)),
            read(
                channel,
                configuredStream(META_COLUMNS, SyncMode.FULL_REFRESH, cursor = null),
                snapshotRow(1, 10, "foo"),
            ),
        )
    }

    // Case c: a stream without meta columns in its catalog, in the same source.

    @Test fun testNoMetaColumnsStdioJson() = testNoMetaColumns(Channel.STDIO_JSON)

    @Test fun testNoMetaColumnsSocketJson() = testNoMetaColumns(Channel.SOCKET_JSON)

    @Test fun testNoMetaColumnsSocketProtobuf() = testNoMetaColumns(Channel.SOCKET_PROTOBUF)

    private fun testNoMetaColumns(channel: Channel) {
        for (syncMode in listOf(SyncMode.INCREMENTAL, SyncMode.FULL_REFRESH)) {
            assertEquals(
                listOf(row(1, 10, "foo")),
                read(
                    channel,
                    configuredStream(emptyMap(), syncMode, cursor = "amount"),
                    snapshotRow(1, 10, "foo"),
                ),
                "$syncMode",
            )
        }
    }

    // A source-defined cursor which is not a meta column, like xmin in Postgres.

    @Test fun testOtherSourceDefinedCursorStdioJson() = testOtherCursor(Channel.STDIO_JSON)

    @Test fun testOtherSourceDefinedCursorSocketJson() = testOtherCursor(Channel.SOCKET_JSON)

    @Test
    fun testOtherSourceDefinedCursorSocketProtobuf() = testOtherCursor(Channel.SOCKET_PROTOBUF)

    private fun testOtherCursor(channel: Channel) {
        assertEquals(
            listOf(row(1, 10, "foo")),
            read(
                channel,
                configuredStream(emptyMap(), SyncMode.INCREMENTAL, cursor = null),
                snapshotRow(1, 10, "foo"),
            ),
        )
    }

    /** It takes the global cursor column, not just any meta column, to decorate the records. */
    @Test
    fun testOtherSourceDefinedCursorWithMetaColumnsSocketProtobuf() {
        assertEquals(
            listOf(row(1, 10, "foo") + mapOf(DELETED_AT to null, UPDATED_AT to null)),
            read(
                Channel.SOCKET_PROTOBUF,
                configuredStream(META_COLUMNS - CURSOR, SyncMode.INCREMENTAL, cursor = null),
                snapshotRow(1, 10, "foo"),
            ),
        )
    }

    /**
     * The type of a meta column in the configured catalog is not validated. Values are encoded with
     * the connector's type, as the catalog's type can't encode them.
     */
    @Test
    fun testMetaColumnTypeMismatchSocketProtobuf() {
        assertEquals(
            INCREMENTAL_ROWS,
            read(
                Channel.SOCKET_PROTOBUF,
                configuredStream(
                    META_COLUMNS + (CURSOR to STRING_SCHEMA),
                    SyncMode.INCREMENTAL,
                    cursor = CURSOR,
                ),
                *incrementalPayloads(),
            ),
        )
    }

    /**
     * A user-defined cursor on a stream whose catalog still lists meta columns: a connection which
     * used to run CDC, or a table which really has `_ab_` columns. The connector may not know them.
     */
    @Test
    fun testUserDefinedCursorSocketProtobuf() {
        assertEquals(
            listOf(
                row(1, 10, "foo", cursor = null, deletedAt = null, updatedAt = null) +
                    ("_ab_unknown" to null),
            ),
            read(
                Channel.SOCKET_PROTOBUF,
                configuredStream(
                    META_COLUMNS + ("_ab_unknown" to """{"type":"boolean"}"""),
                    SyncMode.INCREMENTAL,
                    cursor = "amount",
                ),
                snapshotRow(1, 10, "foo"),
            ),
        )
    }

    /** With [Global] state the meta columns are in [Stream.schema] already. */
    @Test
    fun testGlobalIncremental() {
        val metaColumns: Map<String, String> = META_COLUMNS + (EVENT_SERIAL_NO to STRING_SCHEMA)
        for (channel in Channel.entries) {
            assertEquals(
                INCREMENTAL_ROWS.map { it + (EVENT_SERIAL_NO to null) },
                read(
                    channel,
                    configuredStream(metaColumns, SyncMode.INCREMENTAL, cursor = CURSOR),
                    *incrementalPayloads(),
                    cursorConfiguration = CdcCursor,
                    expectedSchema = TABLE_COLUMNS + metaColumns.keys,
                ),
                "$channel",
            )
        }
    }

    /** With [Global] state a full refresh stream is only decorated if it has a primary key. */
    @Test
    fun testGlobalFullRefreshWithoutConfiguredPrimaryKeySocketProtobuf() {
        assertEquals(
            listOf(row(1, 10, "foo", cursor = null, deletedAt = null, updatedAt = null)),
            read(
                Channel.SOCKET_PROTOBUF,
                configuredStream(META_COLUMNS, SyncMode.FULL_REFRESH, cursor = null)
                    .withPrimaryKey(emptyList()),
                snapshotRow(1, 10, "foo"),
                cursorConfiguration = CdcCursor,
            ),
        )
    }

    private fun read(
        channel: Channel,
        configuredStream: ConfiguredAirbyteStream,
        vararg rows: NativeRecordPayload,
        cursorConfiguration: CursorConfiguration = UserDefinedCursor,
        // The rest of the CDK reads Stream.schema as the columns of the table.
        expectedSchema: Set<String> = TABLE_COLUMNS,
        changesOf: (Int) -> Map<EmittedField, FieldValueChange>? = { null },
    ): List<Map<String, Any?>> {
        val clock: Clock = ClockFactory().fixed()
        val outputConsumer = BufferingOutputConsumer(clock)
        val handler = BufferingCatalogValidationFailureHandler()
        val stateManager: StateManager =
            StateManagerFactory(
                    TestMetadataQuerierFactory,
                    TestDecorator,
                    outputConsumer,
                    handler,
                    channel.medium.name,
                    channel.format.name,
                )
                .create(
                    configuration(cursorConfiguration),
                    ConfiguredAirbyteCatalog().withStreams(listOf(configuredStream)),
                    EmptyInputState,
                )
        assertEquals(emptyList<CatalogValidationFailure>(), handler.get())
        val stream: Stream = stateManager.feeds.filterIsInstance<Stream>().single()
        assertEquals(expectedSchema, stream.schema.map { it.id }.toSet())
        val feedBootstrap: FeedBootstrap<*> =
            FeedBootstrap.create(
                outputConsumer,
                TestDecorator,
                stateManager,
                stream,
                channel.format,
                channel.medium,
                BUFFER_SIZE,
                clock,
            )
        val dataChannel = FeedBootstrapTest.InMemorySocketDataChannel()
        val properties: Map<String, String> = mapOf("partition_id" to "p1")
        return when (channel) {
            Channel.STDIO_JSON -> {
                val consumer = feedBootstrap.streamRecordConsumers().getValue(stream.id)
                rows.forEachIndexed { i, row -> consumer.accept(row, changesOf(i)) }
                outputConsumer.records().map { jsonRecord(Jsons.valueToTree(it)) }
            }
            Channel.SOCKET_JSON -> {
                val socket = SocketJsonOutputConsumer(dataChannel, clock, BUFFER_SIZE, properties)
                val consumer =
                    feedBootstrap.streamJsonSocketRecordConsumers(socket).getValue(stream.id)
                rows.forEachIndexed { i, row -> consumer.accept(row, changesOf(i)) }
                socket.close()
                dataChannel.bytes.toString(Charsets.UTF_8).lines().filter(String::isNotBlank).map {
                    jsonRecord(Jsons.readTree(it)["record"])
                }
            }
            Channel.SOCKET_PROTOBUF -> {
                val socket =
                    SocketProtobufOutputConsumer(dataChannel, clock, BUFFER_SIZE, properties)
                val consumer = feedBootstrap.streamProtoRecordConsumers(socket).getValue(stream.id)
                rows.forEachIndexed { i, row -> consumer.accept(row, changesOf(i)) }
                socket.close()
                val input = ByteArrayInputStream(dataChannel.bytes.toByteArray())
                generateSequence { AirbyteMessageProtobuf.parseDelimitedFrom(input) }
                    .map { protobufRecord(it.record, configuredStream) }
                    .toList()
            }
        }
    }

    private fun jsonRecord(record: JsonNode): Map<String, Any?> =
        record["data"].properties().associate { (id: String, value: JsonNode) ->
            id to
                when {
                    value.isNull -> null
                    value.isIntegralNumber -> value.longValue()
                    else -> value.asText()
                }
        } +
            changes(
                record["meta"]?.get("changes")?.map {
                    it["field"].asText() + " " + it["change"].asText()
                },
            )

    private fun changes(changes: List<String>?): Map<String, Any?> =
        if (changes.isNullOrEmpty()) emptyMap() else mapOf("changes" to changes.joinToString())

    private fun protobufRecord(
        record: AirbyteRecordMessageProtobuf,
        configuredStream: ConfiguredAirbyteStream,
    ): Map<String, Any?> {
        val columns: List<String> =
            configuredStream.stream.jsonSchema["properties"].properties().map { it.key }.sorted()
        val byPosition: Map<String, Any?> =
            columns
                .mapIndexed { index: Int, id: String ->
                    id to (record.dataList.getOrNull(index)?.let(::protobufValue) ?: MISSING)
                }
                .associate { (id: String, value: Any) -> id to value.takeUnless { it == NULL } }
        return changes(record.meta.changesList.map { "${it.field} ${it.change}" }) +
            if (record.dataCount == columns.size) byPosition
            else byPosition + ("wrong data count" to record.dataCount)
    }

    private fun protobufValue(value: AirbyteValueProtobuf): Any =
        when (value.valueCase) {
            AirbyteValueProtobuf.ValueCase.NULL -> NULL
            AirbyteValueProtobuf.ValueCase.INTEGER -> value.integer
            AirbyteValueProtobuf.ValueCase.STRING -> value.string
            else -> error("unexpected ${value.valueCase}")
        }

    private fun snapshotRow(id: Int, amount: Int, note: String): NativeRecordPayload =
        mutableMapOf(
            "ID" to FieldValueEncoder(id, IntCodec),
            "amount" to FieldValueEncoder(amount, IntCodec),
            "note" to FieldValueEncoder(note, TextCodec),
        )

    private fun changeRow(
        id: Int,
        amount: Int?,
        note: String?,
        version: Long,
        isDelete: Boolean,
    ): NativeRecordPayload =
        mutableMapOf(
            "ID" to FieldValueEncoder(id, IntCodec),
            "amount" to FieldValueEncoder(amount, IntCodec),
            "note" to FieldValueEncoder(note, TextCodec),
            CURSOR to FieldValueEncoder(version, LongCodec),
            UPDATED_AT to FieldValueEncoder(CHANGE_TS, CdcOffsetDateTimeCodec),
            DELETED_AT to
                if (isDelete) FieldValueEncoder(CHANGE_TS, CdcOffsetDateTimeCodec)
                else FieldValueEncoder(null, NullCodec),
        )

    private fun configuredStream(
        metaColumns: Map<String, String>,
        syncMode: SyncMode,
        cursor: String?,
    ): ConfiguredAirbyteStream {
        val properties: ObjectNode = Jsons.objectNode()
        // Deliberately not in sorted order.
        (mapOf("note" to STRING_SCHEMA, "ID" to INTEGER_SCHEMA, "amount" to INTEGER_SCHEMA) +
                metaColumns)
            .forEach { (id: String, schema: String) ->
                properties.set<JsonNode>(id, Jsons.readTree(schema))
            }
        val jsonSchema: ObjectNode = Jsons.objectNode().put("type", "object")
        jsonSchema.set<JsonNode>("properties", properties)
        return ConfiguredAirbyteStream()
            .withStream(
                AirbyteStream()
                    .withName("tbl")
                    .withNamespace("ns")
                    .withJsonSchema(jsonSchema)
                    .withSupportedSyncModes(listOf(SyncMode.FULL_REFRESH, SyncMode.INCREMENTAL))
                    .withSourceDefinedCursor(cursor == null || cursor == CURSOR)
                    .withSourceDefinedPrimaryKey(listOf(listOf("ID"))),
            )
            .withSyncMode(syncMode)
            .withDestinationSyncMode(DestinationSyncMode.APPEND)
            .withCursorField(listOfNotNull(cursor))
            .withPrimaryKey(listOf(listOf("ID")))
    }

    private fun configuration(cursor: CursorConfiguration): SourceConfiguration =
        FakeSourceConfiguration(
            realHost = "localhost",
            realPort = 1234,
            sshTunnel = SshNoTunnelMethod,
            sshConnectionOptions = SshConnectionOptions.fromAdditionalProperties(emptyMap()),
            cursor = cursor,
            maxConcurrency = 1,
            checkpointTargetInterval = Duration.ofDays(1),
        )

    /** Like source-mssql: more global meta fields than a per-stream catalog lists. */
    enum class TestMetaField(override val type: FieldType) : MetaField {
        CDC_CURSOR(CdcIntegerMetaFieldType),
        CDC_EVENT_SERIAL_NO(CdcStringMetaFieldType);

        override val id: String
            get() = MetaField.META_PREFIX + name.lowercase()
    }

    object TestDecorator : MetaFieldDecorator {
        override val globalCursor: MetaField = TestMetaField.CDC_CURSOR

        override val globalMetaFields: Set<MetaField> =
            setOf(
                TestMetaField.CDC_CURSOR,
                TestMetaField.CDC_EVENT_SERIAL_NO,
                CommonMetaField.CDC_UPDATED_AT,
                CommonMetaField.CDC_DELETED_AT,
            )

        override fun decorateRecordData(
            timestamp: OffsetDateTime,
            globalStateValue: OpaqueStateValue?,
            stream: Stream,
            recordData: ObjectNode,
        ) {
            recordData.put(CURSOR, SNAPSHOT_VERSION)
            recordData.set<JsonNode>(UPDATED_AT, CdcOffsetDateTimeCodec.encode(timestamp))
            recordData.putNull(DELETED_AT)
        }

        override fun decorateRecordData(
            timestamp: OffsetDateTime,
            globalStateValue: OpaqueStateValue?,
            stream: Stream,
            recordData: NativeRecordPayload,
        ) {
            recordData[CURSOR] = FieldValueEncoder(SNAPSHOT_VERSION, LongCodec)
            recordData[UPDATED_AT] = FieldValueEncoder(timestamp, CdcOffsetDateTimeCodec)
            recordData[DELETED_AT] = FieldValueEncoder(null, NullCodec)
        }
    }

    object TestMetadataQuerierFactory : MetadataQuerier.Factory<SourceConfiguration> {
        override fun session(config: SourceConfiguration): MetadataQuerier =
            object : MetadataQuerier {
                override fun streamNamespaces(): List<String> = listOf("ns")

                override fun streamNames(streamNamespace: String?): List<StreamIdentifier> =
                    listOf(StreamIdentifier.from(configuredDescriptor))

                override fun fields(streamID: StreamIdentifier): List<EmittedField> =
                    listOf(
                        EmittedField("ID", IntFieldType),
                        EmittedField("amount", IntFieldType),
                        EmittedField("note", StringFieldType),
                    )

                override fun primaryKey(streamID: StreamIdentifier): List<List<String>> =
                    listOf(listOf("ID"))

                override fun extraChecks() {}

                override fun close() {}
            }

        private val configuredDescriptor = StreamDescriptor().withName("tbl").withNamespace("ns")
    }

    companion object {
        const val BUFFER_SIZE = 8192
        const val CURSOR = "_ab_cdc_cursor"
        const val UPDATED_AT = "_ab_cdc_updated_at"
        const val DELETED_AT = "_ab_cdc_deleted_at"
        const val EVENT_SERIAL_NO = "_ab_cdc_event_serial_no"
        const val SNAPSHOT_VERSION = 100L
        const val NULL = "<null>"
        const val MISSING = "<missing>"
        const val INTEGER_SCHEMA = """{"type":"number","airbyte_type":"integer"}"""
        const val STRING_SCHEMA = """{"type":"string"}"""

        /** Emission time of the records, from [ClockFactory.fixed]. */
        val SYNC_TS: OffsetDateTime = OffsetDateTime.parse("2069-04-20T00:00:00Z")
        val CHANGE_TS: OffsetDateTime = OffsetDateTime.parse("2069-04-20T01:02:03Z")

        val META_COLUMNS: Map<String, String> =
            mapOf(
                CURSOR to INTEGER_SCHEMA,
                UPDATED_AT to STRING_SCHEMA,
                DELETED_AT to STRING_SCHEMA,
            )

        /** The prefix of the meta columns sorts after `ID` and before the other two. */
        val TABLE_COLUMNS: Set<String> = setOf("ID", "amount", "note")

        /** What is expected of `incrementalPayloads`. */
        val INCREMENTAL_ROWS: List<Map<String, Any?>> =
            listOf(
                row(1, 10, "foo", cursor = SNAPSHOT_VERSION, deletedAt = null, updatedAt = SYNC_TS),
                row(2, null, null, cursor = 101L, deletedAt = CHANGE_TS, updatedAt = CHANGE_TS),
                // The defaults must be back after a record which overrode every one of them.
                row(3, 30, null, cursor = SNAPSHOT_VERSION, deletedAt = null, updatedAt = SYNC_TS),
                row(4, 40, "bar", cursor = 102L, deletedAt = null, updatedAt = CHANGE_TS),
            )

        private fun row(id: Long, amount: Long?, note: String?): Map<String, Any?> =
            mapOf("ID" to id, "amount" to amount, "note" to note)

        private fun row(
            id: Long,
            amount: Long?,
            note: String?,
            cursor: Long?,
            deletedAt: OffsetDateTime?,
            updatedAt: OffsetDateTime?,
        ): Map<String, Any?> =
            row(id, amount, note) +
                mapOf(
                    CURSOR to cursor,
                    DELETED_AT to deletedAt?.let { CdcOffsetDateTimeCodec.encode(it).asText() },
                    UPDATED_AT to updatedAt?.let { CdcOffsetDateTimeCodec.encode(it).asText() },
                )
    }
}
