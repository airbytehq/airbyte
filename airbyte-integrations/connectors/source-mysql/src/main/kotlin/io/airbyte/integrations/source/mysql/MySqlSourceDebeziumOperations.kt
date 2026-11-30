/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mysql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.FloatNode
import com.fasterxml.jackson.databind.node.NullNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.data.DoubleCodec
import io.airbyte.cdk.data.FloatCodec
import io.airbyte.cdk.data.JsonCodec
import io.airbyte.cdk.data.JsonEncoder
import io.airbyte.cdk.data.LeafAirbyteSchemaType
import io.airbyte.cdk.data.NullCodec
import io.airbyte.cdk.discover.CommonMetaField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.jdbc.FloatFieldType
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.LongFieldType
import io.airbyte.cdk.jdbc.StringFieldType
import io.airbyte.cdk.output.sockets.FieldValueEncoder
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.cdc.AbortDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.CdcPartitionReaderDebeziumOperations
import io.airbyte.cdk.read.cdc.CdcPartitionsCreatorDebeziumOperations
import io.airbyte.cdk.read.cdc.DebeziumOffset
import io.airbyte.cdk.read.cdc.DebeziumPropertiesBuilder
import io.airbyte.cdk.read.cdc.DebeziumRecordKey
import io.airbyte.cdk.read.cdc.DebeziumRecordValue
import io.airbyte.cdk.read.cdc.DebeziumSchemaHistory
import io.airbyte.cdk.read.cdc.DebeziumWarmStartState
import io.airbyte.cdk.read.cdc.DeserializedRecord
import io.airbyte.cdk.read.cdc.InvalidDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.RelationalColumnCustomConverter
import io.airbyte.cdk.read.cdc.ResetDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.ValidDebeziumWarmStartState
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.cdk.util.Jsons
import io.debezium.connector.mysql.MySqlConnector
import io.debezium.connector.mysql.gtid.MySqlGtidSet
import io.debezium.document.DocumentReader
import io.debezium.document.DocumentWriter
import io.debezium.relational.history.HistoryRecord
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLSyntaxErrorException
import java.sql.Statement
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.random.nextInt
import org.apache.kafka.connect.json.JsonConverterConfig
import org.apache.kafka.connect.source.SourceRecord
import org.apache.mina.util.Base64

@Singleton
class MySqlSourceDebeziumOperations(
    val jdbcConnectionFactory: JdbcConnectionFactory,
    val configuration: MySqlSourceConfiguration,
    random: Random = Random.Default,
) :
    CdcPartitionsCreatorDebeziumOperations<MySqlSourceCdcPosition>,
    CdcPartitionReaderDebeziumOperations<MySqlSourceCdcPosition> {
    private val log = KotlinLogging.logger {}
    private val cdcIncrementalConfiguration: CdcIncrementalConfiguration by lazy {
        configuration.incrementalConfiguration as CdcIncrementalConfiguration
    }

    @Suppress("UNCHECKED_CAST")
    override fun deserializeRecord(
        key: DebeziumRecordKey,
        value: DebeziumRecordValue,
        stream: Stream,
    ): DeserializedRecord {
        val before: JsonNode = value.before
        val after: JsonNode = value.after
        val source: JsonNode = value.source
        val isDelete: Boolean = after.isNull
        // Use either `before` or `after` as the record data, depending on the nature of the change.
        val data: ObjectNode = (if (isDelete) before else after) as ObjectNode
        // Turn string representations of numbers into BigDecimals.

        val resultRow: NativeRecordPayload = mutableMapOf()
        for (field in stream.schema) {
            when (field.type.airbyteSchemaType) {
                LeafAirbyteSchemaType.INTEGER,
                LeafAirbyteSchemaType.NUMBER -> {
                    val textNode: TextNode? = data[field.id] as? TextNode
                    if (textNode != null) {
                        val bigDecimal = BigDecimal(textNode.textValue()).stripTrailingZeros()
                        data.put(field.id, bigDecimal)
                    }
                }
                LeafAirbyteSchemaType.JSONB -> {
                    val textNode: TextNode? = data[field.id] as? TextNode
                    if (textNode != null) {
                        data.set<JsonNode>(field.id, Jsons.readTree(textNode.textValue()))
                    }
                }
                LeafAirbyteSchemaType.BINARY -> {
                    val textNode: TextNode? = data[field.id] as? TextNode
                    if (textNode != null) {
                        val bytes: ByteArray =
                            Base64.decodeBase64(textNode.textValue().toByteArray())
                        data.set<JsonNode>(field.id, Jsons.binaryNode(bytes))
                    }
                }
                else -> {
                    /* no-op */
                }
            }
            data[field.id] ?: continue
            when (data[field.id]) {
                is NullNode -> {
                    resultRow[field.id] = FieldValueEncoder(null, NullCodec)
                }
                else -> {
                    val codec: JsonCodec<*> =
                        when (field.type) {
                            FloatFieldType ->
                                if (data[field.id] is FloatNode) FloatCodec else DoubleCodec
                            else -> field.type.jsonEncoder as JsonCodec<*>
                        }
                    @Suppress("UNCHECKED_CAST")
                    resultRow[field.id] =
                        FieldValueEncoder(
                            codec.decode(data[field.id]),
                            codec as JsonCodec<Any>,
                        )
                }
            }
        }
        // Set _ab_cdc_updated_at and _ab_cdc_deleted_at meta-field values.
        val transactionMillis: Long = source["ts_ms"].asLong()
        val transactionOffsetDateTime: OffsetDateTime =
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(transactionMillis), ZoneOffset.UTC)
        resultRow[CommonMetaField.CDC_UPDATED_AT.id] =
            FieldValueEncoder(
                transactionOffsetDateTime,
                CommonMetaField.CDC_UPDATED_AT.type.jsonEncoder as JsonEncoder<Any>,
            )

        resultRow[CommonMetaField.CDC_DELETED_AT.id] =
            FieldValueEncoder(
                if (isDelete) transactionOffsetDateTime else null,
                (if (isDelete) CommonMetaField.CDC_DELETED_AT.type.jsonEncoder else NullCodec)
                    as JsonEncoder<Any>,
            )

        // Set _ab_cdc_log_file and _ab_cdc_log_pos meta-field values.
        val position = MySqlSourceCdcPosition(source["file"].asText(), source["pos"].asLong())

        resultRow[MySqlSourceCdcMetaFields.CDC_LOG_FILE.id] =
            FieldValueEncoder(
                position.fileName,
                MySqlSourceCdcMetaFields.CDC_LOG_FILE.type.jsonEncoder as JsonEncoder<Any>,
            )

        resultRow[MySqlSourceCdcMetaFields.CDC_LOG_POS.id] =
            FieldValueEncoder(
                position.position.toDouble(),
                MySqlSourceCdcMetaFields.CDC_LOG_POS.type.jsonEncoder as JsonEncoder<Any>,
            )

        // Set the _ab_cdc_cursor meta-field value.
        resultRow[MySqlSourceCdcMetaFields.CDC_CURSOR.id] =
            FieldValueEncoder(
                position.cursorValue,
                MySqlSourceCdcMetaFields.CDC_CURSOR.type.jsonEncoder as JsonEncoder<Any>,
            )

        // Return a DeserializedRecord instance.
        return DeserializedRecord(resultRow, emptyMap())
    }

    override fun findStreamNamespace(key: DebeziumRecordKey, value: DebeziumRecordValue): String? =
        value.source["db"]?.asText()

    override fun findStreamName(key: DebeziumRecordKey, value: DebeziumRecordValue): String? =
        value.source["table"]?.asText()

    override fun deserializeState(
        opaqueStateValue: OpaqueStateValue,
    ): DebeziumWarmStartState {
        val debeziumState: UnvalidatedDeserializedState =
            try {
                deserializeStateUnvalidated(opaqueStateValue)
            } catch (e: Exception) {
                log.error(e) { "Error deserializing incumbent state value." }
                return AbortDebeziumWarmStartState(
                    "Error deserializing incumbent state value: ${e.message}",
                )
            }
        return validate(debeziumState)
    }

    /**
     * Checks if GTIDs from previously saved state (debeziumInput) are still valid on DB. And also
     * check if binlog exists or not.
     *
     * Validate is not supposed to perform on synthetic state.
     *
     * When the saved offset has no usable GTID set (missing, JSON null, or the string `"null"`),
     * skip GTID containment and purge checks and validate the saved binlog file instead. An empty
     * saved set would otherwise treat every server GTID as unseen and abort on any `gtid_purged`
     * overlap before the binlog fallback can run.
     */
    private fun validate(debeziumState: UnvalidatedDeserializedState): DebeziumWarmStartState {
        val savedStateOffset: SavedOffset = parseSavedOffset(debeziumState)
        if (usesBinlogFallback(savedStateOffset.gtidSet)) {
            return validateSavedBinlog(debeziumState, savedStateOffset)
        }

        val (_: MySqlSourceCdcPosition, gtidSet: String?) = queryPositionAndGtids()
        if (gtidSet.isNullOrEmpty()) {
            return abortCdcSync(
                "Connector used GTIDs previously, but MySQL server does not know of any GTIDs or they are not enabled",
            )
        }

        val savedGtidSet = MySqlGtidSet(savedStateOffset.gtidSet)
        val availableGtidSet = MySqlGtidSet(gtidSet)
        if (!savedGtidSet.isContainedWithin(availableGtidSet)) {
            return abortCdcSync(
                "Connector last known GTIDs are $savedGtidSet, but MySQL server only has $availableGtidSet",
            )
        }

        // newGtidSet is gtids from server that hasn't been seen by this connector yet. If the set
        // exists, check that they are not purged, or we may lose those data.
        val newGtidSet = availableGtidSet.subtract(savedGtidSet)
        if (!newGtidSet.isEmpty) {
            val purgedGtidSet = queryPurgedIds()
            if (!purgedGtidSet.isEmpty && !newGtidSet.subtract(purgedGtidSet).equals(newGtidSet)) {
                return abortCdcSync(
                    "Connector has not seen GTIDs $newGtidSet, but MySQL server has purged $purgedGtidSet",
                )
            }
        }
        return ValidDebeziumWarmStartState(debeziumState.offset, debeziumState.schemaHistory)
    }

    private fun validateSavedBinlog(
        debeziumState: UnvalidatedDeserializedState,
        savedStateOffset: SavedOffset,
    ): DebeziumWarmStartState {
        val existingLogFiles: List<String> = getBinaryLogFileNames()
        if (!savedBinlogIsPresent(savedStateOffset.position.fileName, existingLogFiles)) {
            return abortCdcSync(
                "Connector last known binlog file ${savedStateOffset.position.fileName} is not found in the server. Server has $existingLogFiles",
            )
        }
        // Parse already treated the saved GTIDs as absent. Drop them from the offset
        // Debezium will load so a literal "null" (or blank) value is not written back.
        return ValidDebeziumWarmStartState(
            offsetWithoutUnusableGtids(debeziumState.offset),
            debeziumState.schemaHistory,
        )
    }

    private fun abortCdcSync(reason: String): InvalidDebeziumWarmStartState =
        when (cdcIncrementalConfiguration.invalidCdcCursorPositionBehavior) {
            InvalidCdcCursorPositionBehavior.FAIL_SYNC ->
                AbortDebeziumWarmStartState(
                    "Saved offset no longer present on the server, please reset the connection, " +
                        "and then increase binlog retention and/or increase sync frequency. " +
                        "$reason.",
                )
            InvalidCdcCursorPositionBehavior.RESET_SYNC ->
                ResetDebeziumWarmStartState(
                    "Saved offset no longer present on the server. $reason.",
                )
        }

    data class SavedOffset(val position: MySqlSourceCdcPosition, val gtidSet: String?)

    enum class CdcStateValidateResult {
        VALID,
        INVALID_ABORT,
        INVALID_RESET,
    }

    override fun position(offset: DebeziumOffset): MySqlSourceCdcPosition =
        Companion.position(offset)

    override fun position(recordValue: DebeziumRecordValue): MySqlSourceCdcPosition? {
        val file: JsonNode = recordValue.source["file"]?.takeIf { it.isTextual } ?: return null
        val pos: JsonNode = recordValue.source["pos"]?.takeIf { it.isIntegralNumber } ?: return null
        return MySqlSourceCdcPosition(file.asText(), pos.asLong())
    }

    override fun position(sourceRecord: SourceRecord): MySqlSourceCdcPosition? {
        val offset: Map<String, *> = sourceRecord.sourceOffset()
        val file: Any = offset["file"] ?: return null
        val pos: Long = offset["pos"] as? Long ?: return null
        return MySqlSourceCdcPosition(file.toString(), pos)
    }

    override fun generateColdStartOffset(): DebeziumOffset {
        val (mySqlSourceCdcPosition: MySqlSourceCdcPosition, gtidSet: String?) =
            queryPositionAndGtids()
        val topicPrefixName: String = DebeziumPropertiesBuilder.sanitizeTopicPrefix(databaseName)
        val timestamp: Instant = Instant.now()
        val key: ArrayNode =
            Jsons.arrayNode().apply {
                add(databaseName)
                add(Jsons.objectNode().apply { put("server", topicPrefixName) })
            }
        val value: ObjectNode =
            Jsons.objectNode().apply {
                put("ts_sec", timestamp.epochSecond)
                put("file", mySqlSourceCdcPosition.fileName)
                put("pos", mySqlSourceCdcPosition.position)
                if (gtidSet != null) {
                    put("gtids", gtidSet)
                }
            }
        val offset = DebeziumOffset(mapOf(key to value))
        log.info { "Constructed synthetic $offset." }
        return offset
    }

    private fun queryPositionAndGtids(): Pair<MySqlSourceCdcPosition, String?> {
        jdbcConnectionFactory.get().use { connection: Connection ->
            connection.createStatement().use { stmt: Statement ->
                try {
                    // Syntax for MySQL version < 8.4
                    return parseBinaryLogStatus(stmt, "SHOW MASTER STATUS")
                } catch (_: SQLSyntaxErrorException) {
                    // Syntax for MySQL version >= 8.4
                    return parseBinaryLogStatus(stmt, "SHOW BINARY LOG STATUS")
                }
            }
        }
    }

    private fun parseBinaryLogStatus(
        stmt: Statement,
        query: String,
    ): Pair<MySqlSourceCdcPosition, String?> {
        stmt.executeQuery(query).use { rs: ResultSet ->
            if (!rs.next()) throw ConfigErrorException("No results for query: {{$query}}")
            val file = EmittedField("File", StringFieldType)
            val pos = EmittedField("Position", LongFieldType)
            val gtids = EmittedField("Executed_Gtid_Set", StringFieldType)
            val mySqlSourceCdcPosition =
                MySqlSourceCdcPosition(
                    fileName =
                        rs.getString(file.id)?.takeUnless { rs.wasNull() }
                            ?: throw ConfigErrorException(
                                "No value for ${file.id} in: {{$query}}",
                            ),
                    position =
                        rs.getLong(pos.id).takeUnless { rs.wasNull() || it <= 0 }
                            ?: throw ConfigErrorException(
                                "No value for ${pos.id} in: {{$query}}",
                            ),
                )
            if (rs.metaData.columnCount <= 4) {
                // This value exists only in MySQL 5.6.5 or later.
                return mySqlSourceCdcPosition to null
            }
            val gtidSet: String? =
                rs.getString(gtids.id)
                    ?.takeUnless { rs.wasNull() || it.isBlank() }
                    ?.trim()
                    ?.replace("\n", "")
                    ?.replace("\r", "")
            return mySqlSourceCdcPosition to gtidSet
        }
    }

    private fun queryPurgedIds(): MySqlGtidSet {
        val purgedGtidField = EmittedField("@@global.gtid_purged", StringFieldType)
        jdbcConnectionFactory.get().use { connection: Connection ->
            connection.createStatement().use { stmt: Statement ->
                val sql = "SELECT @@global.gtid_purged"
                stmt.executeQuery(sql).use { rs: ResultSet ->
                    if (!rs.next()) throw ConfigErrorException("No results for query: $sql")
                    return MySqlGtidSet(rs.getString(purgedGtidField.id))
                }
            }
        }
    }

    private fun getBinaryLogFileNames(): List<String> {
        // Very old MySQL version (4.x) has different output of SHOW BINARY LOGS output.
        return jdbcConnectionFactory.get().use { connection: Connection ->
            connection.createStatement().use { stmt: Statement ->
                val sql = "SHOW BINARY LOGS"
                stmt.executeQuery(sql).use { rs: ResultSet ->
                    generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
                }
            }
        }
    }

    override fun generateColdStartProperties(streams: List<Stream>): Map<String, String> =
        DebeziumPropertiesBuilder()
            .with(commonProperties)
            // https://debezium.io/documentation/reference/2.2/connectors/mysql.html#mysql-property-snapshot-mode
            // We use the recovery property cause using this mode will instruct Debezium to
            // construct the db schema history. Note that we used to use schema_only_recovery mode
            // instead, but this mode has been deprecated.
            .with("snapshot.mode", "recovery")
            .buildMap()

    override fun generateWarmStartProperties(streams: List<Stream>): Map<String, String> =
        DebeziumPropertiesBuilder().with(commonProperties).withStreams(streams).buildMap()

    override fun serializeState(
        offset: DebeziumOffset,
        schemaHistory: DebeziumSchemaHistory?,
    ): OpaqueStateValue {
        val stateNode: ObjectNode = Jsons.objectNode()
        // Serialize offset.
        val offsetNode: JsonNode =
            Jsons.objectNode().apply {
                for ((k, v) in offset.wrapped) {
                    put(Jsons.writeValueAsString(k), Jsons.writeValueAsString(v))
                }
            }
        stateNode.set<JsonNode>(MYSQL_CDC_OFFSET, offsetNode)
        // Serialize schema history.
        if (schemaHistory != null) {
            val uncompressedString: String =
                schemaHistory.wrapped.joinToString(separator = "\n") {
                    DocumentWriter.defaultWriter().write(it.document())
                }
            if (uncompressedString.length <= MAX_UNCOMPRESSED_LENGTH) {
                stateNode.put(MYSQL_DB_HISTORY, uncompressedString)
            } else {
                stateNode.put(IS_COMPRESSED, true)
                val baos = ByteArrayOutputStream()
                val builder = StringBuilder()
                GZIPOutputStream(baos).writer(Charsets.UTF_8).use { it.write(uncompressedString) }

                builder.append("\"")
                builder.append(Base64.encodeBase64(baos.toByteArray()).toString(Charsets.UTF_8))
                builder.append("\"")

                stateNode.put(MYSQL_DB_HISTORY, builder.toString())
            }
        }
        return Jsons.objectNode().apply { set<JsonNode>(STATE, stateNode) }
    }

    val databaseName: String = configuration.namespaces.first()
    val serverID: Int = random.nextInt(MIN_SERVER_ID..MAX_SERVER_ID)

    val commonProperties: Map<String, String> by lazy {
        val tunnelSession: TunnelSession = jdbcConnectionFactory.ensureTunnelSession()
        val dbzPropertiesBuilder =
            DebeziumPropertiesBuilder()
                .withDefault()
                .withConnector(MySqlConnector::class.java)
                .withDebeziumName(databaseName)
                .withHeartbeats(configuration.debeziumHeartbeatInterval) // TEMP
                // This to make sure that binary data represented as a base64-encoded String.
                // https://debezium.io/documentation/reference/2.2/connectors/mysql.html#mysql-property-binary-handling-mode
                .with("binary.handling.mode", "base64")
                // This is to make sure that numbers are represented as strings.
                .with("decimal.handling.mode", "string")
                // This is to make sure that temporal data is represented without loss of precision.
                .with("time.precision.mode", "adaptive_time_microseconds")
                // https://debezium.io/documentation/reference/2.2/connectors/mysql.html#mysql-property-snapshot-mode
                .with("snapshot.mode", "when_needed")
                // https://debezium.io/documentation/reference/2.2/connectors/mysql.html#mysql-property-snapshot-locking-mode
                // This is to make sure other database clients are allowed to write to a table while
                // Airbyte is taking a snapshot. There is a risk involved that if any database
                // client
                // makes a schema change then the sync might break
                .with("snapshot.locking.mode", "none")
                // https://debezium.io/documentation/reference/2.2/connectors/mysql.html#mysql-property-include-schema-changes
                .with("include.schema.changes", "false")
                .with(
                    "connect.keep.alive.interval.ms",
                    configuration.debeziumKeepAliveInterval.toMillis().toString(),
                )
                .withDatabase(configuration.jdbcProperties)
                // Fully-qualified Debezium SSL properties; the binlog client ignores the JDBC
                // driver's ssl properties.
                .with(configuration.debeziumSslProperties)
                .withDatabase("hostname", tunnelSession.address.hostName)
                .withDatabase("port", tunnelSession.address.port.toString())
                .withDatabase("dbname", databaseName)
                .withDatabase("server.id", serverID.toString())
                .withDatabase("include.list", databaseName)
                .withOffset()
                .withSchemaHistory()
                .run {
                    val converters =
                        buildList<Class<out RelationalColumnCustomConverter>> {
                            if (!configuration.treatTinyint1AsInteger) {
                                add(MySqlSourceCdcBooleanConverter::class.java)
                            }
                            add(MySqlSourceCdcTemporalConverter::class.java)
                        }
                    withConverters(*converters.toTypedArray())
                }

        cdcIncrementalConfiguration.serverTimezone
            ?.takeUnless { it.isBlank() }
            ?.let { dbzPropertiesBuilder.withDatabase("connectionTimezone", it) }

        dbzPropertiesBuilder.buildMap()
    }

    companion object {
        // Constants defining a range for the random value picked for the database.server.id
        // Debezium property which uniquely identifies the binlog consumer.
        // https://debezium.io/documentation/reference/stable/connectors/mysql.html#mysql-property-database-server-id
        const val MIN_SERVER_ID = 5400
        const val MAX_SERVER_ID = 6400

        const val MAX_UNCOMPRESSED_LENGTH = 1024 * 1024
        const val STATE = "state"
        const val MYSQL_CDC_OFFSET = "mysql_cdc_offset"
        const val MYSQL_DB_HISTORY = "mysql_db_history"
        const val IS_COMPRESSED = "is_compressed"

        /**
         * The name of the Debezium property that contains the unique name for the Debezium
         * connector.
         */
        const val CONNECTOR_NAME_PROPERTY: String = "name"

        /** Configuration for offset state key/value converters. */
        val INTERNAL_CONVERTER_CONFIG: Map<String, String> =
            java.util.Map.of(JsonConverterConfig.SCHEMAS_ENABLE_CONFIG, false.toString())

        internal fun deserializeStateUnvalidated(
            opaqueStateValue: OpaqueStateValue,
        ): UnvalidatedDeserializedState {
            val stateNode: ObjectNode = opaqueStateValue[STATE] as ObjectNode
            // Deserialize offset.
            val offsetNode: ObjectNode = stateNode[MYSQL_CDC_OFFSET] as ObjectNode
            val offsetMap: Map<JsonNode, JsonNode> =
                offsetNode
                    .properties()
                    .asSequence()
                    .map { (k, v) -> Jsons.readTree(k) to Jsons.readTree(v.textValue()) }
                    .toMap()
            if (offsetMap.size != 1) {
                throw RuntimeException("Offset object should have 1 key in $opaqueStateValue")
            }
            val offset = DebeziumOffset(offsetMap)
            // Deserialize schema history.
            val schemaNode: JsonNode =
                stateNode[MYSQL_DB_HISTORY] ?: return UnvalidatedDeserializedState(offset)
            val isCompressed: Boolean = stateNode[IS_COMPRESSED]?.asBoolean() ?: false
            val uncompressedString: String =
                if (isCompressed) {
                    val textValue: String = schemaNode.textValue()
                    val compressedBytes: ByteArray =
                        textValue.substring(1, textValue.length - 1).toByteArray(Charsets.UTF_8)
                    val decoded = Base64.decodeBase64(compressedBytes)
                    GZIPInputStream(ByteArrayInputStream(decoded)).reader(Charsets.UTF_8).readText()
                } else {
                    schemaNode.textValue()
                }
            val schemaHistoryList: List<HistoryRecord> =
                uncompressedString
                    .lines()
                    .filter { it.isNotBlank() }
                    .map { HistoryRecord(DocumentReader.defaultReader().read(it)) }
            return UnvalidatedDeserializedState(offset, DebeziumSchemaHistory(schemaHistoryList))
        }

        data class UnvalidatedDeserializedState(
            val offset: DebeziumOffset,
            val schemaHistory: DebeziumSchemaHistory? = null,
        )

        internal fun position(offset: DebeziumOffset): MySqlSourceCdcPosition {
            if (offset.wrapped.size != 1) {
                throw ConfigErrorException("Expected exactly 1 key in $offset")
            }
            val offsetValue: ObjectNode = offset.wrapped.values.first() as ObjectNode
            return MySqlSourceCdcPosition(offsetValue["file"].asText(), offsetValue["pos"].asLong())
        }

        internal fun parseSavedOffset(debeziumState: UnvalidatedDeserializedState): SavedOffset {
            val position: MySqlSourceCdcPosition = position(debeziumState.offset)
            val gtidSet: String? =
                usableSavedGtidSet(debeziumState.offset.wrapped.values.first()["gtids"])
            return SavedOffset(position, gtidSet)
        }

        /**
         * A saved `gtids` value is usable only when it is a nonempty text GTID set. JSON null, the
         * string `"null"`, blanks, and non-text nodes are treated as absent.
         */
        internal fun usableSavedGtidSet(gtids: JsonNode?): String? =
            gtids?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() && it != "null" }

        /**
         * Remove unusable `gtids` from the offset handed to Debezium. Parse already ignores those
         * values, but CdcPartitionsCreator writes the wrapped map verbatim. Leaving `"null"` in
         * place can make engine startup fail after a successful binlog-file warm start.
         */
        internal fun offsetWithoutUnusableGtids(offset: DebeziumOffset): DebeziumOffset {
            if (offset.wrapped.size != 1) {
                throw ConfigErrorException("Expected exactly 1 key in $offset")
            }
            val (key, value) = offset.wrapped.entries.first()
            val valueNode = value as? ObjectNode ?: return offset
            if (!valueNode.has("gtids") || usableSavedGtidSet(valueNode["gtids"]) != null) {
                return offset
            }
            val sanitized = valueNode.deepCopy()
            sanitized.remove("gtids")
            return DebeziumOffset(mapOf(key to sanitized))
        }

        /**
         * Missing or unusable saved GTIDs must not run GTID purge/containment checks. Those checks
         * treat an empty saved set as "every server GTID is unseen" and abort when `gtid_purged` is
         * nonempty.
         */
        internal fun usesBinlogFallback(savedGtidSet: String?): Boolean =
            savedGtidSet.isNullOrBlank()

        /**
         * Null or unusable saved GTIDs only skip GTID checks. The binlog fallback still aborts when
         * the saved file is no longer on the server.
         */
        internal fun savedBinlogIsPresent(
            savedFileName: String,
            existingLogFiles: List<String>,
        ): Boolean = existingLogFiles.contains(savedFileName)

        /**
         * Whether GTID purge overlap would abort a warm start if GTID checks ran. Used to lock the
         * Codex scenario: empty saved GTIDs + nonempty `gtid_purged` must not abort.
         */
        internal fun purgedGtidsAbortWarmStart(
            savedGtidSet: String?,
            availableGtidSet: String?,
            purgedGtidSet: String?,
        ): Boolean {
            if (usesBinlogFallback(savedGtidSet)) {
                return false
            }
            val saved = MySqlGtidSet(savedGtidSet)
            val available = MySqlGtidSet(availableGtidSet)
            val purged = MySqlGtidSet(purgedGtidSet)
            val newGtidSet = available.subtract(saved)
            return !newGtidSet.isEmpty &&
                !purged.isEmpty &&
                !newGtidSet.subtract(purged).equals(newGtidSet)
        }
    }
}
