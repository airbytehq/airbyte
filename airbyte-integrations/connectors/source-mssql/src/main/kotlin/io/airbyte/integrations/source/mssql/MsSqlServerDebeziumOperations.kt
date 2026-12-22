/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.data.BigDecimalCodec
import io.airbyte.cdk.data.BigDecimalIntegerCodec
import io.airbyte.cdk.data.BinaryCodec
import io.airbyte.cdk.data.DoubleCodec
import io.airbyte.cdk.data.FloatCodec
import io.airbyte.cdk.data.IntCodec
import io.airbyte.cdk.data.JsonCodec
import io.airbyte.cdk.data.JsonEncoder
import io.airbyte.cdk.data.LongCodec
import io.airbyte.cdk.data.NullCodec
import io.airbyte.cdk.data.TextCodec
import io.airbyte.cdk.discover.CommonMetaField
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.output.sockets.FieldValueEncoder
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.cdc.AbortDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.CdcPartitionReaderDebeziumOperations
import io.airbyte.cdk.read.cdc.CdcPartitionsCreatorDebeziumOperations
import io.airbyte.cdk.read.cdc.DebeziumOffset
import io.airbyte.cdk.read.cdc.DebeziumPropertiesBuilder
import io.airbyte.cdk.read.cdc.DebeziumPropertiesBuilder.Companion.AIRBYTE_HEARTBEAT_TIMEOUT_SECONDS
import io.airbyte.cdk.read.cdc.DebeziumRecordKey
import io.airbyte.cdk.read.cdc.DebeziumRecordValue
import io.airbyte.cdk.read.cdc.DebeziumSchemaHistory
import io.airbyte.cdk.read.cdc.DebeziumWarmStartState
import io.airbyte.cdk.read.cdc.DeserializedRecord
import io.airbyte.cdk.read.cdc.InvalidDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.PartiallyOrdered
import io.airbyte.cdk.read.cdc.ResetDebeziumWarmStartState
import io.airbyte.cdk.read.cdc.ValidDebeziumWarmStartState
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.SyncMode
import io.debezium.connector.sqlserver.Lsn
import io.debezium.connector.sqlserver.SqlServerConnector
import io.debezium.document.DocumentReader
import io.debezium.document.DocumentWriter
import io.debezium.relational.history.HistoryRecord
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.sql.Connection
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.collections.plus
import org.apache.kafka.connect.source.SourceRecord
import org.apache.mina.util.Base64
import org.jetbrains.annotations.VisibleForTesting

data class MsSqlServerCdcPosition(val lsn: String) : PartiallyOrdered<MsSqlServerCdcPosition> {
    override fun compareTo(other: MsSqlServerCdcPosition): Int {
        return lsn.compareTo(other.lsn)
    }
}

internal data class CaptureInstance(
    val sourceSchema: String,
    val sourceTable: String,
    val captureInstanceName: String,
)

@Singleton
class MsSqlServerDebeziumOperations(
    private val jdbcConnectionFactory: JdbcConnectionFactory,
    private val configuration: MsSqlServerSourceConfiguration,
    private val configuredCatalog: ConfiguredAirbyteCatalog? = null,
) :
    CdcPartitionsCreatorDebeziumOperations<MsSqlServerCdcPosition>,
    CdcPartitionReaderDebeziumOperations<MsSqlServerCdcPosition> {

    // Generates globally unique cursor values for CDC records by combining
    // current timestamp with an incrementing counter. This ensures monotonically
    // increasing values across sync restarts and avoids collisions.
    val cdcCursorGenerator = AtomicLong(Instant.now().epochSecond * 100_000_000 + 1)

    private val log = KotlinLogging.logger {}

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
        val recordData: JsonNode = if (isDelete) before else after

        // Convert JsonNode to NativeRecordPayload based on stream schema
        val resultRow: NativeRecordPayload = mutableMapOf()

        // Process fields based on stream schema (following MySQL pattern)
        for (field in stream.schema) {
            val fieldValue = recordData[field.id] ?: continue
            when {
                fieldValue.isNull -> {
                    resultRow[field.id] = FieldValueEncoder(null, NullCodec)
                }
                else -> {
                    // Use the field's jsonEncoder if available, otherwise fall back to TextCodec
                    val codec: JsonCodec<*> = field.type.jsonEncoder as? JsonCodec<*> ?: TextCodec

                    // Handle numeric and binary values from Debezium (can come as JSON strings or
                    // numbers)
                    val decodedValue =
                        when {
                            // BigDecimal: handle both string and number
                            fieldValue.isTextual && codec is BigDecimalCodec ->
                                java.math.BigDecimal(fieldValue.asText())
                            fieldValue.isNumber && codec is BigDecimalCodec ->
                                fieldValue.decimalValue()

                            // BigDecimal-integer (NUMERIC/DECIMAL with scale 0):
                            // Debezium emits these as JSON strings or numbers
                            fieldValue.isTextual && codec is BigDecimalIntegerCodec ->
                                java.math.BigDecimal(fieldValue.asText())
                            fieldValue.isNumber && codec is BigDecimalIntegerCodec ->
                                fieldValue.decimalValue()

                            // Int: handle both string and number
                            fieldValue.isTextual && codec is IntCodec -> fieldValue.asText().toInt()
                            fieldValue.isNumber && codec is IntCodec -> fieldValue.intValue()

                            // Long: handle both string and number
                            fieldValue.isTextual && codec is LongCodec ->
                                fieldValue.asText().toLong()
                            fieldValue.isNumber && codec is LongCodec -> fieldValue.longValue()

                            // Float: handle both string and number
                            fieldValue.isTextual && codec is FloatCodec ->
                                fieldValue.asText().toFloat()
                            fieldValue.isNumber && codec is FloatCodec -> fieldValue.floatValue()

                            // Double: handle both string and number
                            fieldValue.isTextual && codec is DoubleCodec ->
                                fieldValue.asText().toDouble()
                            fieldValue.isNumber && codec is DoubleCodec -> fieldValue.doubleValue()

                            // Binary: handle base64 string
                            fieldValue.isTextual && codec is BinaryCodec ->
                                java.nio.ByteBuffer.wrap(
                                    java.util.Base64.getDecoder().decode(fieldValue.asText()),
                                )
                            else -> codec.decode(fieldValue)
                        }

                    resultRow[field.id] = FieldValueEncoder(decodedValue, codec as JsonCodec<Any>)
                }
            }
        }

        // Set CDC meta-field values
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

        // Set MSSQL-specific CDC meta-fields
        val commitLsn = source["commit_lsn"].asText()
        resultRow[MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_LSN.id] =
            FieldValueEncoder(
                commitLsn,
                MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_LSN.type.jsonEncoder
                    as JsonEncoder<Any>,
            )
        resultRow[MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.id] =
            FieldValueEncoder(
                cdcCursorGenerator.getAndIncrement(),
                MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.type.jsonEncoder
                    as JsonEncoder<Any>,
            )

        val eventSerialNo = source["event_serial_no"]?.asInt()?.let { "$it" } ?: "0"
        resultRow[MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_EVENT_SERIAL_NO.id] =
            FieldValueEncoder(
                eventSerialNo,
                MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_EVENT_SERIAL_NO.type.jsonEncoder
                    as JsonEncoder<Any>,
            )

        // Return a DeserializedRecord instance.
        return DeserializedRecord(resultRow, changes = emptyMap())
    }

    override fun position(recordValue: DebeziumRecordValue): MsSqlServerCdcPosition? {
        val commitLsn = recordValue.source["commit_lsn"]?.asText()
        return commitLsn?.let { MsSqlServerCdcPosition(it) }
    }

    override fun position(sourceRecord: SourceRecord): MsSqlServerCdcPosition? {
        val commitLsn: String =
            sourceRecord.sourceOffset()[("commit_lsn")]?.toString() ?: return null
        return MsSqlServerCdcPosition(commitLsn)
    }

    override fun position(offset: DebeziumOffset): MsSqlServerCdcPosition {
        if (offset.wrapped.size != 1) {
            throw IllegalArgumentException("Expected exactly 1 key in $offset")
        }
        val offsetValue = offset.wrapped.values.first() as ObjectNode
        val commitLsn = offsetValue["commit_lsn"].asText()
        return MsSqlServerCdcPosition(commitLsn)
    }

    override fun serializeState(
        offset: DebeziumOffset,
        schemaHistory: DebeziumSchemaHistory?,
    ): JsonNode {
        // The idle check must see Debezium's raw offset: sanitizeOffset undoes the heartbeat
        // write that shows Debezium read past the saved transaction.
        val stateOffset: DebeziumOffset =
            advanceIdleOffset(offset)
                ?: keepSnapshotCompleted(
                    sanitizeOffset(offset),
                    lastLoadedOffset ?: coldStartOffset,
                )

        val stateNode: ObjectNode = Jsons.objectNode()
        // Serialize offset.
        val offsetNode: JsonNode =
            Jsons.objectNode().apply {
                for ((k, v) in stateOffset.wrapped) {
                    put(Jsons.writeValueAsString(k), Jsons.writeValueAsString(v))
                }
            }
        stateNode.set<JsonNode>(MSSQL_CDC_OFFSET, offsetNode)

        val realSchemaHistory: List<HistoryRecord>? = schemaHistory?.wrapped
        if (realSchemaHistory != null) {
            val uncompressedString: String =
                realSchemaHistory.joinToString(separator = "\n") {
                    DocumentWriter.defaultWriter().write(it.document())
                }
            if (uncompressedString.length <= MSSQL_MAX_UNCOMPRESSED_LENGTH) {
                stateNode.put(MSSQL_DB_HISTORY, uncompressedString)
                stateNode.put(MSSQL_IS_COMPRESSED, false)
            } else {
                stateNode.put(MSSQL_IS_COMPRESSED, true)
                val baos = ByteArrayOutputStream()
                val builder = StringBuilder()
                GZIPOutputStream(baos).writer(Charsets.UTF_8).use { it.write(uncompressedString) }

                builder.append("\"")
                builder.append(Base64.encodeBase64(baos.toByteArray()).toString(Charsets.UTF_8))
                builder.append("\"")

                stateNode.put(MSSQL_DB_HISTORY, builder.toString())
            }
        }
        return Jsons.objectNode().apply { set<JsonNode>(MSSQL_STATE, stateNode) }
    }

    override fun deserializeState(opaqueStateValue: JsonNode): DebeziumWarmStartState {
        // Set again below only if this round starts from the saved offset; a reset or abort
        // must not leave an earlier round's offset as the comparison point.
        lastLoadedOffset = null
        validatedStartLsns = emptyMap()
        val stateNode = opaqueStateValue[MSSQL_STATE]
        val offsetNode = stateNode[MSSQL_CDC_OFFSET] as JsonNode
        val offsetMap: Map<JsonNode, JsonNode> =
            offsetNode
                .fieldNames()
                .asSequence()
                .map { k -> Jsons.readTree(k) to Jsons.readTree(offsetNode[k].textValue()) }
                .toMap()

        // Handle legacy state with multiple offset keys (e.g., different database name casings)
        val finalOffsetMap =
            when {
                offsetMap.size == 1 -> offsetMap
                offsetMap.size > 1 -> {
                    log.warn {
                        "Found ${offsetMap.size} offset keys in saved state. This may be from a legacy connector version. " +
                            "Selecting the offset with the highest LSN (most recent position)."
                    }

                    // Select the offset with the highest LSN
                    val selectedEntry =
                        offsetMap.entries.maxByOrNull { (_, value) ->
                            val offsetValue = value as ObjectNode
                            val commitLsn = offsetValue["commit_lsn"]?.asText()
                            try {
                                commitLsn?.let { Lsn.valueOf(it) } ?: Lsn.NULL
                            } catch (e: Exception) {
                                log.warn(e) { "Failed to parse LSN from offset value: $value" }
                                Lsn.NULL
                            }
                        }

                    if (selectedEntry == null) {
                        throw RuntimeException(
                            "Unable to select valid offset from multiple keys in $opaqueStateValue",
                        )
                    }

                    log.info {
                        "Selected offset key with commit_lsn='${(selectedEntry.value as ObjectNode)["commit_lsn"]?.asText()}' " +
                            "from ${offsetMap.size} available offset keys."
                    }

                    mapOf(selectedEntry.key to selectedEntry.value)
                }
                else ->
                    throw RuntimeException(
                        "Offset object must have at least 1 key in $opaqueStateValue",
                    )
            }

        val offset = DebeziumOffset(finalOffsetMap)

        // Check if the saved LSN is valid
        val savedLsn =
            try {
                val offsetValue = offset.wrapped.values.first() as ObjectNode
                val commitLsn = offsetValue["commit_lsn"].asText()
                Lsn.valueOf(commitLsn)
            } catch (e: Exception) {
                log.error(e) { "Failed to parse saved LSN from offset: $offset" }
                return abortCdcSync("Invalid LSN format in saved offset")
            }

        // Validate the saved LSN is still available in SQL Server
        var startLsnsAtValidation: Map<String, Lsn> = emptyMap()
        val isLsnValid =
            try {
                jdbcConnectionFactory.get().use { connection: Connection ->
                    val captureInstances = getAccessibleCaptureInstances(connection)
                    val configuredCaptureInstances =
                        validateConfiguredStreamsAreAccessible(captureInstances)
                    // Before validating, so any later cleanup shows up as a changed start_lsn.
                    startLsnsAtValidation =
                        try {
                            captureInstanceStartLsns(
                                connection,
                                configuredCaptureInstances.map { it.captureInstanceName },
                            )
                        } catch (e: Exception) {
                            log.warn(e) { "Could not read capture instance start LSNs." }
                            emptyMap()
                        }
                    validateLsnStillAvailable(savedLsn, configuredCaptureInstances)
                }
            } catch (e: ConfigErrorException) {
                // Permission/configuration mismatch. Re-throw the config error so
                // CdcPartitionCreator identify this as
                // abort as resetting the sync won't help here.
                throw e
            } catch (e: Exception) {
                log.error(e) { "Failed to validate LSN availability: ${savedLsn}" }
                false
            }

        if (!isLsnValid) {
            return abortCdcSync(
                "Saved LSN '${savedLsn}' is no longer available in SQL Server transaction logs",
            )
        }

        val historyNode = stateNode[MSSQL_DB_HISTORY]
        val schemaHistory: DebeziumSchemaHistory? = historyNode?.let {
            val isCompressed: Boolean = stateNode[MSSQL_IS_COMPRESSED]?.asBoolean() ?: false
            val uncompressedString: String =
                if (isCompressed) {
                    val textValue: String = it.textValue()
                    val compressedBytes: ByteArray =
                        textValue.substring(1, textValue.length - 1).toByteArray(Charsets.UTF_8)
                    val decoded = Base64.decodeBase64(compressedBytes)

                    GZIPInputStream(ByteArrayInputStream(decoded)).reader(Charsets.UTF_8).readText()
                } else {
                    it.textValue()
                }
            val schemaHistoryList: List<HistoryRecord> =
                uncompressedString
                    .lines()
                    .filter { it.isNotBlank() }
                    .map { HistoryRecord(DocumentReader.defaultReader().read(it)) }
            DebeziumSchemaHistory(schemaHistoryList)
        }
        // If the schema history is empty or null, we want to abort the sync
        // and run a recovery snapshot.
        if (schemaHistory == null || schemaHistory.wrapped.isEmpty()) {
            return AbortDebeziumWarmStartState(
                "Schema history missing with existing offset. " +
                    "Previous snapshot was incomplete, please refresh the connection.",
            )
        }

        // Store the loaded offset for heartbeat sanitization comparison
        lastLoadedOffset = offset
        validatedStartLsns = startLsnsAtValidation

        return ValidDebeziumWarmStartState(offset, schemaHistory)
    }

    // Track the last loaded offset to detect heartbeat corruption
    @VisibleForTesting @Volatile internal var lastLoadedOffset: DebeziumOffset? = null

    /**
     * Sanitizes the offset before saving to state to fix heartbeat-induced corruption. SQL Server
     * heartbeats reset event_serial_no to 0 and change_lsn to NULL, causing duplicate record
     * emission on subsequent syncs.
     *
     * Compares the current offset (read from Debezium) against the offset that was loaded at the
     * start of the sync.
     */
    private fun sanitizeOffset(currentOffset: DebeziumOffset): DebeziumOffset {
        val startingOffset = lastLoadedOffset ?: return currentOffset

        if (startingOffset.wrapped.size != 1 || currentOffset.wrapped.size != 1) {
            return currentOffset
        }

        val offsetKey = currentOffset.wrapped.keys.first()
        val startValue =
            startingOffset.wrapped.values.first() as? ObjectNode ?: return currentOffset
        val currentValue =
            currentOffset.wrapped.values.first() as? ObjectNode ?: return currentOffset

        val startLsn = startValue["commit_lsn"]?.asText()
        val currentLsn = currentValue["commit_lsn"]?.asText()

        // If LSN has progressed, the current offset is valid
        if (startLsn == null || currentLsn == null || startLsn != currentLsn) {
            return currentOffset
        }

        // LSN hasn't progressed - check for heartbeat regression
        val startEventSerialNo = startValue["event_serial_no"]?.asInt()
        val currentEventSerialNo = currentValue["event_serial_no"]?.asInt()
        val startChangeLsn = startValue["change_lsn"]
        val currentChangeLsn = currentValue["change_lsn"]

        val eventSerialNoRegressed =
            startEventSerialNo != null &&
                startEventSerialNo > 0 &&
                (currentEventSerialNo == null || currentEventSerialNo == 0)

        // Check if change_lsn has regressed to NULL (either JSON null or string "NULL")
        val changeLsnRegressed =
            startChangeLsn != null &&
                !startChangeLsn.isNull &&
                (currentChangeLsn == null ||
                    currentChangeLsn.isNull ||
                    (currentChangeLsn.isTextual && currentChangeLsn.asText() == "NULL"))

        if (!eventSerialNoRegressed && !changeLsnRegressed) {
            return currentOffset
        }

        // Heartbeat has corrupted the offset - restore starting values
        log.info {
            "Detected heartbeat offset regression at LSN $currentLsn. " +
                "Preserving event_serial_no=$startEventSerialNo and change_lsn=${startChangeLsn?.asText()} " +
                "from starting offset (current had event_serial_no=$currentEventSerialNo, change_lsn=${currentChangeLsn?.asText()})"
        }

        val sanitizedValue = currentValue.deepCopy()
        if (eventSerialNoRegressed) {
            // eventSerialNoRegressed implies startEventSerialNo != null.
            sanitizedValue.put("event_serial_no", startEventSerialNo)
        }
        if (changeLsnRegressed && !startChangeLsn.isNull) {
            sanitizedValue.set<JsonNode>("change_lsn", startChangeLsn)
        }

        return DebeziumOffset(mapOf(offsetKey to sanitizedValue))
    }

    // sys.fn_cdc_get_max_lsn() when this sync's CDC read started, i.e. the CDK's upper bound.
    // deserializeState does not clear it: the CDK fixes the upper bound once per sync and reuses
    // it in every round.
    @Volatile private var syncUpperBound: Lsn? = null

    // The latest synthetic offset, which a cold start or reset round begins from.
    // deserializeState does not clear it: in round 1 the CDK creates the synthetic offset for the
    // upper bound before deserializeState, and a reset reuses that offset without calling
    // generateColdStartOffset again. Clearing it would drop snapshot_completed after the reset.
    @Volatile private var coldStartOffset: DebeziumOffset? = null

    // Each configured capture instance's start_lsn, read when the saved offset was validated.
    @VisibleForTesting @Volatile internal var validatedStartLsns: Map<String, Lsn> = emptyMap()

    private fun advanceIdleOffset(offset: DebeziumOffset): DebeziumOffset? {
        val startingOffset = lastLoadedOffset ?: return null
        val upperBound = syncUpperBound ?: return null
        return idleOffsetAdvance(offset, startingOffset, upperBound) { after, upTo ->
            try {
                isSafeToAdvance(after, upTo)
            } catch (e: Exception) {
                log.warn(e) {
                    "Could not check whether the CDC offset can move from $after to $upTo."
                }
                false
            }
        }
    }

    /**
     * Returns the offset to save when this sync's CDC read made no progress, or null to keep
     * Debezium's offset.
     *
     * Debezium only advances `commit_lsn` to real transactions (`cdc.lsn_time_mapping` rows with
     * `tran_id <> 0x00`). When the captured tables are idle, `commit_lsn` stays put while the CDC
     * cleanup job moves every capture instance's low watermark forward through SQL Server's
     * no-change entries, until the saved LSN falls out of retention and the next sync fails.
     *
     * This moves the offset to [upperBound], the server's max LSN at the start of the read, but
     * only when nothing can be skipped: the LSN did not move, the saved transaction was read to its
     * end (`change_lsn` is null, which Debezium writes after scanning past it), and
     * [isSafeToAdvance] confirms on the server that nothing lies between the two positions.
     * `snapshot_completed` makes Debezium resume after [upperBound] rather than at it; Debezium's
     * own read target is never past the last real transaction, so starting at [upperBound] would
     * put the start after the end.
     */
    internal fun idleOffsetAdvance(
        offset: DebeziumOffset,
        startingOffset: DebeziumOffset,
        upperBound: Lsn,
        isSafeToAdvance: (from: Lsn, to: Lsn) -> Boolean,
    ): DebeziumOffset? {
        if (offset.wrapped.size != 1 || startingOffset.wrapped.size != 1) return null
        val offsetKey = offset.wrapped.keys.first()
        if (offsetKey != startingOffset.wrapped.keys.first()) return null
        val currentValue = offset.wrapped.values.first() as? ObjectNode ?: return null
        val startValue = startingOffset.wrapped.values.first() as? ObjectNode ?: return null

        val commitLsnText = currentValue["commit_lsn"]?.asText() ?: return null
        if (commitLsnText != startValue["commit_lsn"]?.asText()) return null
        val commitLsn =
            try {
                Lsn.valueOf(commitLsnText)
            } catch (e: Exception) {
                return null
            }
        if (!commitLsn.isAvailable || upperBound <= commitLsn) return null

        if (!isNullChangeLsn(currentValue["change_lsn"])) {
            log.info {
                "Not advancing idle CDC offset at $commitLsn: the transaction at that LSN " +
                    "may not be fully read."
            }
            return null
        }
        if (!isSafeToAdvance(commitLsn, upperBound)) {
            log.info {
                "Not advancing idle CDC offset at $commitLsn: the server does not confirm that " +
                    "nothing lies between it and $upperBound."
            }
            return null
        }

        val advancedValue =
            currentValue.deepCopy().apply {
                remove("snapshot")
                put("commit_lsn", upperBound.toString())
                put("change_lsn", Lsn.NULL.toString())
                put("event_serial_no", 0)
                put(SNAPSHOT_COMPLETED, true)
            }
        log.info {
            "Advancing idle CDC offset from $commitLsn to $upperBound; no transactions in between."
        }
        return DebeziumOffset(mapOf(offsetKey to advancedValue))
    }

    /**
     * Keeps `snapshot_completed` from [startingOffset] while the LSN has not moved. Debezium drops
     * the flag when it writes a heartbeat offset. Without it, the next sync starts at the saved LSN
     * instead of after it: from a cold start, it re-reads the transaction the snapshot already
     * covered, and from a no-change LSN (a cold start on an idle database, or an advanced idle
     * offset) Debezium starts past its own read target and `fn_cdc_get_all_changes` fails when
     * `max_iteration_transactions` is 0.
     */
    internal fun keepSnapshotCompleted(
        offset: DebeziumOffset,
        startingOffset: DebeziumOffset?,
    ): DebeziumOffset {
        if (startingOffset == null) return offset
        if (offset.wrapped.size != 1 || startingOffset.wrapped.size != 1) return offset
        val currentValue = offset.wrapped.values.first() as? ObjectNode ?: return offset
        val startValue = startingOffset.wrapped.values.first() as? ObjectNode ?: return offset
        if (startValue[SNAPSHOT_COMPLETED]?.asBoolean() != true) return offset
        if (currentValue[SNAPSHOT_COMPLETED]?.asBoolean() == true) return offset
        if (currentValue["commit_lsn"]?.asText() != startValue["commit_lsn"]?.asText()) {
            return offset
        }
        val keptValue = currentValue.deepCopy().apply { put(SNAPSHOT_COMPLETED, true) }
        return DebeziumOffset(mapOf(offset.wrapped.keys.first() to keptValue))
    }

    private fun isNullChangeLsn(changeLsn: JsonNode?): Boolean =
        changeLsn == null ||
            changeLsn.isNull ||
            (changeLsn.isTextual && changeLsn.asText() == Lsn.NULL.toString())

    /**
     * Whether the saved offset can move from [from] to [to] without skipping changes:
     * 1. no real (`tran_id <> 0x00`) transaction in `(from, to]`,
     * 2. `cdc.lsn_time_mapping` still reaches [to], and
     * 3. no configured capture instance's `start_lsn` changed since the saved offset was validated,
     *    and none was dropped.
     *
     * Check 3 runs last. CDC cleanup moves `start_lsn` before it deletes rows, one capture instance
     * at a time, so cleanup that ran during this sync shows up as a changed `start_lsn` and this
     * sync keeps its offset; the next sync's validation decides whether the offset still holds.
     * Comparing against validation, rather than requiring every instance to cover [from], lets a
     * capture instance created after [from] (a table added later) through.
     */
    @VisibleForTesting
    internal fun isSafeToAdvance(from: Lsn, to: Lsn): Boolean {
        val startLsnsAtValidation = validatedStartLsns
        if (startLsnsAtValidation.isEmpty()) return false
        return jdbcConnectionFactory.get().use { connection: Connection ->
            val mappingOk =
                connection
                    .prepareStatement(
                        """
                        SELECT
                            CASE WHEN EXISTS (SELECT 1 FROM cdc.lsn_time_mapping
                                WHERE tran_id <> 0x00 AND start_lsn > ? AND start_lsn <= ?)
                                THEN 1 ELSE 0 END AS has_transactions,
                            CASE WHEN EXISTS (SELECT 1 FROM cdc.lsn_time_mapping
                                WHERE start_lsn >= ?)
                                THEN 1 ELSE 0 END AS reaches_upper_bound
                        """
                            .trimIndent(),
                    )
                    .use { statement ->
                        statement.queryTimeout = IDLE_CHECK_TIMEOUT_SECONDS
                        statement.setBytes(1, from.binary)
                        statement.setBytes(2, to.binary)
                        statement.setBytes(3, to.binary)
                        statement.executeQuery().use {
                            it.next() &&
                                it.getInt("has_transactions") == 0 &&
                                it.getInt("reaches_upper_bound") == 1
                        }
                    }
            if (!mappingOk) return@use false
            captureInstanceStartLsns(
                connection,
                startLsnsAtValidation.keys.toList(),
                IDLE_CHECK_TIMEOUT_SECONDS,
            ) == startLsnsAtValidation
        }
    }

    /** `start_lsn` of each named capture instance that still exists. */
    private fun captureInstanceStartLsns(
        connection: Connection,
        instanceNames: List<String>,
        queryTimeoutSeconds: Int = 0,
    ): Map<String, Lsn> {
        if (instanceNames.isEmpty()) return emptyMap()
        val placeholders = instanceNames.joinToString(",") { "?" }
        return connection
            .prepareStatement(
                "SELECT capture_instance, sys.fn_cdc_get_min_lsn(capture_instance) AS start_lsn " +
                    "FROM cdc.change_tables WHERE capture_instance IN ($placeholders)",
            )
            .use { statement ->
                statement.queryTimeout = queryTimeoutSeconds
                instanceNames.forEachIndexed { i, name -> statement.setString(i + 1, name) }
                statement.executeQuery().use {
                    buildMap {
                        while (it.next()) {
                            put(
                                it.getString("capture_instance"),
                                Lsn.valueOf(it.getBytes("start_lsn")),
                            )
                        }
                    }
                }
            }
    }

    /**
     * Running sys.fn_cdc_get_min_lsn(capture_instance) will query for the entire capture instance
     * (also tables that are not configured). If the current user doesn't have access to one of the
     * tables, this function will return zero LSN which is invalid.
     *
     * We are calling sys.sp_cdc_help_change_data_capture which returns all capture instances
     * accessible to the user and map it to the Airbyte configured catalog to ensure the user have
     * access to all tables.
     */
    @VisibleForTesting
    internal fun getAccessibleCaptureInstances(connection: Connection): List<CaptureInstance> {
        val results = mutableListOf<CaptureInstance>()
        connection.createStatement().use { stmt ->
            stmt.executeQuery("EXEC sys.sp_cdc_help_change_data_capture").use { rs ->
                while (rs.next()) {
                    results.add(
                        CaptureInstance(
                            sourceSchema = rs.getString("source_schema"),
                            sourceTable = rs.getString("source_table"),
                            captureInstanceName = rs.getString("capture_instance"),
                        ),
                    )
                }
            }
        }
        return results
    }

    /**
     * Verifies that the user have access to the configured schemas (tables). This maps the output
     * of the sys.sp_cdc_help_change_data_capture with ConfiguredAirbyteCatalog. If the list doesn't
     * match, throw ConfiErrorException with the missing tables to indicate that this is a config
     * error and not a lost LSN.
     */
    private fun validateConfiguredStreamsAreAccessible(
        captureInstances: List<CaptureInstance>,
    ): List<CaptureInstance> {
        if (configuredCatalog == null) {
            log.warn { "Catalog not available, skipping capture instance validation" }
            return captureInstances
        }

        // Build a captureInstanceSet and configuredStreamsSet to compare and identify any selected
        // tables without CDC access
        val captureInstanceSet: Set<Pair<String, String>> =
            captureInstances.map { it.sourceSchema to it.sourceTable }.toSet()

        val configuredStreamsSet: Set<Pair<String, String>> =
            configuredCatalog.streams
                .filter { it.syncMode == SyncMode.INCREMENTAL }
                .mapNotNullTo(mutableSetOf()) {
                    val namespace = it.stream.namespace ?: return@mapNotNullTo null
                    val tableName = it.stream.name ?: return@mapNotNullTo null
                    namespace to tableName
                }

        val missing = configuredStreamsSet - captureInstanceSet

        if (missing.isNotEmpty()) {
            val missingFormatted = missing.joinToString(", ") { (s, t) -> "$s.$t" }
            throw ConfigErrorException(
                "CDC is not available for the following table(s): $missingFormatted. " +
                    "This usually means CDC is not enabled on the table, or the user lacks access. " +
                    "See https://docs.airbyte.com/integrations/sources/mssql#setting-up-cdc-for-mssql for setup instructions." +
                    "After fixing access, refresh the connection to resume the sync.",
            )
        }

        // Return only the capture instances that are configured streams
        return captureInstances.filter {
            (it.sourceSchema to it.sourceTable) in configuredStreamsSet
        }
    }

    /**
     * Validates if the given LSN is still available in SQL Server transaction logs. Returns true if
     * the LSN is available, false otherwise.
     */
    private fun validateLsnStillAvailable(
        lsn: Lsn,
        configuredCaptureInstances: List<CaptureInstance>,
    ): Boolean {
        if (configuredCaptureInstances.isEmpty()) {
            log.warn { " No capture instances found, cannot validate LSN." }
            return false
        }

        jdbcConnectionFactory.get().use { connection: Connection ->
            val instanceNames = configuredCaptureInstances.map { it.captureInstanceName }
            val placeholders = instanceNames.joinToString(",") { "?" }
            // Check if the LSN is within the available range
            // sys.fn_cdc_get_min_lsn returns the minimum available LSN for a capture instance
            // sys.fn_cdc_get_max_lsn returns the current maximum LSN
            // We are running this for each capture instance to avoid zero LSN when the user doesn't
            // have access to
            // one of the not configured schemas.
            val query =
                """
                SELECT
                    MIN(sys.fn_cdc_get_min_lsn(capture_instance)) as min_lsn,
                    sys.fn_cdc_get_max_lsn() as max_lsn
                FROM cdc.change_tables
                WHERE capture_instance IN ($placeholders)
                """
                    .trimIndent()

            connection.prepareStatement(query).use { statement ->
                instanceNames.forEachIndexed { index, name -> statement.setString(index + 1, name) }
                statement.executeQuery().use { resultSet ->
                    if (resultSet.next()) {
                        val minLsnBytes = resultSet.getBytes("min_lsn")
                        val maxLsnBytes = resultSet.getBytes("max_lsn")

                        if (minLsnBytes == null || maxLsnBytes == null) {
                            log.warn { "CDC is not enabled or no LSN range available" }
                            return false
                        }

                        val minLsn = Lsn.valueOf(minLsnBytes)
                        val maxLsn = Lsn.valueOf(maxLsnBytes)

                        log.info { "LSN range parsed - min: $minLsn, max: $maxLsn, saved: $lsn" }

                        // The access check in validateConfiguredStreamsAreAccessible should make
                        // this impossible
                        // (the only documented causes of zero are "instance does not exist" or "no
                        // permission").
                        // Keeping it here so we never query with zero LSN.
                        if (minLsn == Lsn.ZERO) {
                            log.warn {
                                "Min LSN is zero, no CDC capture instances found or insufficient permissions. " +
                                    "Treating saved LSN as invalid."
                            }
                            return false
                        }

                        // Check if saved LSN is within the valid range
                        val isValid = lsn.compareTo(minLsn) >= 0 && lsn.compareTo(maxLsn) <= 0

                        if (!isValid) {
                            log.warn {
                                "Saved LSN '$lsn' is outside the available range [min: $minLsn, max: $maxLsn]. " +
                                    "Transaction logs may have been truncated."
                            }
                        }

                        return isValid
                    }
                    return false
                }
            }
        }
    }

    /**
     * Handles invalid CDC cursor position based on configured behavior. Either fails the sync or
     * resets to start fresh from current position.
     */
    private fun abortCdcSync(reason: String): InvalidDebeziumWarmStartState {
        val cdcConfig =
            configuration.incrementalReplicationConfiguration as CdcIncrementalConfiguration
        return when (cdcConfig.invalidCdcCursorPositionBehavior) {
            InvalidCdcCursorPositionBehavior.FAIL_SYNC ->
                AbortDebeziumWarmStartState(
                    "Saved offset no longer present on the server, please reset the connection. " +
                        "To prevent this, increase transaction log retention and/or increase sync frequency. " +
                        "$reason.",
                )
            InvalidCdcCursorPositionBehavior.RESET_SYNC ->
                ResetDebeziumWarmStartState(
                    "Saved offset no longer present on the server. " +
                        "Automatically resetting to current position. " +
                        "WARNING: Any changes between the saved position and current position will be lost. " +
                        "$reason.",
                )
        }
    }

    /**
     * Gets the current maximum LSN from SQL Server for CDC cold start. This follows the pattern
     * from the old MSSQL connector and returns the Debezium Lsn type for type safety.
     *
     * @return Lsn object representing the current maximum LSN
     * @throws IllegalStateException if CDC is not enabled or LSN cannot be retrieved
     */
    private fun getCurrentMaxLsn(): Lsn {
        // Use jdbcConnectionFactory which handles SSH tunneling
        jdbcConnectionFactory.get().use { connection: Connection ->
            connection.createStatement().use { statement ->
                // Query sys.fn_cdc_get_max_lsn() - no need for USE statement since connection is
                // already to the right database
                val query = "SELECT sys.fn_cdc_get_max_lsn() AS max_lsn"
                statement.executeQuery(query).use { resultSet ->
                    if (resultSet.next()) {
                        val lsnBytes = resultSet.getBytes("max_lsn")
                        if (lsnBytes != null && lsnBytes.isNotEmpty()) {
                            // Use Debezium's Lsn class for proper validation and formatting
                            return Lsn.valueOf(lsnBytes)
                        } else {
                            throw IllegalStateException(
                                "CDC is not enabled or no max LSN available for database '${configuration.databaseName}'. " +
                                    "Please ensure: 1) CDC is enabled on the database, 2) At least one table has CDC enabled, " +
                                    "3) The user has necessary permissions to query CDC functions.",
                            )
                        }
                    } else {
                        throw IllegalStateException(
                            "Failed to query max LSN from database '${configuration.databaseName}'. " +
                                "The query returned no results.",
                        )
                    }
                }
            }
        }
    }

    override fun generateColdStartOffset(): DebeziumOffset {
        val currentLsn = getCurrentMaxLsn()
        // The CDK calls this once per sync to compute the read's upper bound; keep the first.
        if (syncUpperBound == null) syncUpperBound = currentLsn
        val databaseName = configuration.databaseName

        // Create offset structure that matches SQL Server Debezium connector format
        val key =
            Jsons.arrayNode().apply {
                add(databaseName)
                add(
                    Jsons.objectNode().apply {
                        put("server", databaseName)
                        put("database", databaseName)
                    },
                )
            }
        val value =
            Jsons.objectNode().apply {
                put("commit_lsn", currentLsn.toString())
                put("snapshot", true)
                put(SNAPSHOT_COMPLETED, true)
            }

        val offset = DebeziumOffset(mapOf(key to value))
        coldStartOffset = offset
        log.info { "Constructed SQL Server CDC cold start offset with LSN: $currentLsn" }
        return offset
    }

    override fun generateColdStartProperties(streams: List<Stream>): Map<String, String> {
        return generateCommonDebeziumProperties(streams) + ("snapshot.mode" to "recovery")
    }

    override fun generateWarmStartProperties(streams: List<Stream>): Map<String, String> {
        return generateCommonDebeziumProperties(streams) + ("snapshot.mode" to "when_needed")
    }

    private fun generateCommonDebeziumProperties(streams: List<Stream>): Map<String, String> {
        val databaseName = configuration.databaseName
        // schema.include.list is a list of regexes, so quote each schema name
        val schemaList =
            DebeziumPropertiesBuilder.joinIncludeList(
                streams.map { Pattern.quote(it.namespace) }.distinct(),
            )
        val messageKeyColumns = buildMessageKeyColumns(streams)
        val tunnelSession: TunnelSession = jdbcConnectionFactory.ensureTunnelSession()

        // Debezium 3.5 split SQL Server connector properties across two prefixes:
        //  - `database.*` owns the Debezium-level keys (hostname, port, dbname, names, instance)
        //    plus the auth identity (user, password). `database.password` is optional under
        //    Microsoft Entra managed identity.
        //  - `driver.*` is a pass-through to the Microsoft JDBC Driver for SQL Server. Debezium
        //    strips the `driver.` prefix and forwards the key/value to mssql-jdbc as a connection
        //    property. This includes SSL/TLS (`encrypt`, `trustServerCertificate`,
        //    `hostNameInCertificate`, `trustStore`, `trustStorePassword`) and — critically for
        //    Entra ID — the `authentication` mode (`SqlPassword`,
        //    `ActiveDirectoryServicePrincipal`, `ActiveDirectoryManagedIdentity`, etc.).
        //
        // We split the flat `jdbcProperties` map from the config factory accordingly, and:
        //  - hostname/port are always derived from the SSH tunnel session (not from
        //    jdbc_url_params);
        //  - dbname/names always match the configured database;
        //  - user/password always come from the trusted resolved `authentication` mode, not
        //    from any jdbc_url_params leakage (defense against `jdbc_url_params=user=attacker`);
        //  - `authentication` under `driver.*` also comes from the trusted resolved mode for the
        //    same reason.
        val debeziumDatabaseProps: Map<String, String> = buildMap {
            // Auth identity comes from the trusted resolved authentication, never from
            // jdbcProperties (which can be polluted by jdbc_url_params).
            putAll(configuration.authentication.toDebeziumDatabaseProperties())
            // Debezium owns these and they are derived from tunnel session / config.
            // Debezium only puts the hostname in a JDBC URL that `driver.serverName` overrides
            // below, but it validates the value first and no IPv6 literal passes that check.
            put(
                "hostname",
                MssqlConnectionValidation.debeziumHostname(tunnelSession.address.hostName),
            )
            put("port", tunnelSession.address.port.toString())
            put("dbname", databaseName)
            put("names", databaseName)
        }

        val debeziumDriverProps: Map<String, String> = buildMap {
            // Bulk-forward every JDBC connection property (encrypt, trustServerCertificate,
            // hostNameInCertificate, trustStore, trustStorePassword, msiClientId, anything else
            // the config factory placed in jdbcProperties) via Debezium's `driver.*` pass-through
            // to mssql-jdbc. Exclude Debezium-owned keys and the auth identity (user/password)
            // which are handled above under `database.*`.
            putAll(
                configuration.jdbcProperties.filterKeys {
                    it !in DEBEZIUM_RESERVED_DB_KEYS && it !in DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS
                },
            )
            // `authentication` mode comes from the trusted resolved authentication, overriding
            // any stray value from jdbc_url_params.
            putAll(configuration.authentication.toDebeziumDriverProperties())
            // JDBC URL authorities do not support IPv6 literals.
            put("serverName", tunnelSession.address.hostName)
            put("portNumber", tunnelSession.address.port.toString())
        }

        // Debezium is only ever engaged in CDC mode, so this cast always holds.
        val cdcConfiguration =
            configuration.incrementalReplicationConfiguration as CdcIncrementalConfiguration

        return DebeziumPropertiesBuilder()
            .withDefault()
            .withConnector(SqlServerConnector::class.java)
            .withDebeziumName(databaseName)
            .withHeartbeats(configuration.debeziumHeartbeatInterval)
            .withOffset()
            .withSchemaHistory()
            .withStreams(streams)
            .with("include.schema.changes", "false")
            .with("provide.transaction.metadata", "false")
            .with("snapshot.isolation.mode", "read_committed")
            .with("data.query.mode", "function")
            .with("schema.include.list", schemaList)
            .let { builder ->
                if (messageKeyColumns.isNotEmpty()) {
                    builder.with("message.key.columns", messageKeyColumns)
                } else {
                    builder
                }
            }
            .withDatabase(debeziumDatabaseProps)
            .with(debeziumDriverProps.mapKeys { (k, _) -> "driver.$k" })
            // Register the MSSQL custom converter
            .with("converters", "mssql_converter")
            .with("mssql_converter.type", MsSqlServerDebeziumConverter::class.java.name)
            .with("binary.handling.mode", "base64")
            .with("snapshot.locking.mode", "none")
            // `poll.interval.ms` controls how often Debezium queries for new data
            // This value is now configurable and validated to be smaller than heartbeat.interval.ms
            .with("poll.interval.ms", cdcConfiguration.pollIntervalMs.toString())
            // `max.iteration.transactions` limit how many transactions Debezium reads per streaming
            // iteration, counted across every CDC-enabled table in the database. Lower values
            // bound memory, higher values catch up faster. 0 means unbounded: Debezium reads up to
            // the current max LSN in one pass.
            .with(
                "max.iteration.transactions",
                cdcConfiguration.maxIterationTransactions.toString(),
            )
            // Enable heartbeat timeout for MSSQL to detect idle database states
            .with(
                AIRBYTE_HEARTBEAT_TIMEOUT_SECONDS,
                cdcConfiguration.initialWaitingSeconds.toSeconds().toString(),
            )
            .buildMap()
    }

    override fun findStreamName(key: DebeziumRecordKey, value: DebeziumRecordValue): String? {
        return value.source["table"]?.asText()
    }

    override fun findStreamNamespace(key: DebeziumRecordKey, value: DebeziumRecordValue): String? {
        return value.source["schema"]?.asText()
    }

    /**
     * Builds the message.key.columns property value for Debezium. Format:
     * "schema1.table1:keyCol1,keyCol2;schema2.table2:keyCol1,keyCol2" This replicates the logic
     * from the old MSSQL connector's getMessageKeyColumnValue method.
     */
    private fun buildMessageKeyColumns(streams: List<Stream>): String {
        return streams
            .filter { it.configuredPrimaryKey?.isNotEmpty() == true }
            .joinToString(";") { stream ->
                val tableId = "${stream.namespace.escaped()}.${stream.name.escaped()}"
                val keyCols = stream.configuredPrimaryKey!!.joinToString(",") { it.id.escaped() }
                "$tableId:$keyCols"
            }
    }

    /**
     * Escapes special characters for Debezium message key columns. Escapes: space (converted to
     * \s), dollar sign ($), comma (,), period (.), semicolon (;), and colon (:).
     */
    private fun String?.escaped(): String {
        if (this == null) return ""
        return map { char ->
                when (char) {
                    ' ' -> "\\s"
                    '$',
                    ',',
                    '.',
                    ';',
                    ':' -> "\\${char}"
                    else -> char.toString()
                }
            }
            .joinToString("")
    }

    companion object {
        const val MSSQL_MAX_UNCOMPRESSED_LENGTH = 1024 * 1024
        const val MSSQL_STATE = "state"
        const val MSSQL_CDC_OFFSET = "mssql_cdc_offset"
        const val MSSQL_DB_HISTORY = "mssql_db_history"
        const val MSSQL_IS_COMPRESSED = "is_compressed"
        const val SNAPSHOT_COMPLETED = "snapshot_completed"

        /**
         * A timeout only skips this sync's advance; the offset is saved unchanged. CDC cleanup, the
         * only expected blocker, deletes in short batches, so this is generous on purpose.
         */
        const val IDLE_CHECK_TIMEOUT_SECONDS = 60

        /**
         * JDBC property keys that Debezium owns directly under `database.*` and must NOT be set via
         * the bulk `jdbcProperties` passthrough. `hostname`, `port`, `dbname`, `names`, and
         * `instance` are derived from the SSH tunnel session and configured database name.
         *
         * The auth identity keys (`user`, `password`) are pinned to the trusted resolved
         * authentication mode via [DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS] below, so that a mistyped
         * or malicious `jdbc_url_params=user=root` cannot silently override the auth identity.
         */
        private val DEBEZIUM_RESERVED_DB_KEYS: Set<String> =
            setOf("hostname", "port", "dbname", "names", "instance")

        /**
         * Auth identity keys forwarded to Debezium under `database.*` from the trusted resolved
         * authentication mode only (not from `jdbcProperties`, which can be polluted by
         * `jdbc_url_params`). Mirrors the constant in
         * `MsSqlServerSourceConfiguration.toDebeziumDatabaseProperties`.
         */
        private val DEBEZIUM_DATABASE_AUTH_IDENTITY_KEYS: Set<String> = setOf("user", "password")
    }
}
