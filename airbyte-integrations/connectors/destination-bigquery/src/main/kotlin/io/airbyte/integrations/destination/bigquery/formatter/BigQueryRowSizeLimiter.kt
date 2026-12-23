/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.formatter

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.message.EnrichedDestinationRecordAirbyteValue
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.cdk.load.util.serializeToString
import io.airbyte.integrations.destination.bigquery.BigQueryConsts
import io.airbyte.protocol.models.v0.AirbyteRecordMessageMetaChange.Change
import io.airbyte.protocol.models.v0.AirbyteRecordMessageMetaChange.Reason
import java.io.Writer

/** BigQuery documents a limit of 100 MB per row. */
internal const val BIGQUERY_ROW_BUDGET_BYTES = 100_000_000L

internal fun EnrichedDestinationRecordAirbyteValue.hasExistingChanges(): Boolean =
    sourceMeta.changes.isNotEmpty() || declaredFields.values.any { it.changes.isNotEmpty() }

internal class BigQueryRowSizeLimiter(private val budgetBytes: Long) {
    data class Field(val name: String, val size: Long, val nullSize: Long)

    fun changes(
        stream: DestinationStream,
        rowBytes: Long,
        fields: List<Field>,
        hasExistingChanges: Boolean,
    ): List<Meta.Change> {
        if (rowBytes <= budgetBytes) return emptyList()

        val dedupeFields = dedupeFields(stream)
        var remaining = rowBytes
        val changes = mutableListOf<Meta.Change>()
        for (field in fields.sortedByDescending { it.size }) {
            // in sync modes with deduplication, PK and cursor are required and can't be nulled out
            // so we skip them
            if (field.name in dedupeFields) continue
            val change =
                Meta.Change(field.name, Change.NULLED, Reason.DESTINATION_RECORD_SIZE_LIMITATION)
            val changeJson =
                mapOf(
                        "field" to change.field,
                        "change" to change.change.name,
                        "reason" to change.reason.name,
                    )
                    .serializeToString()

            // A comma separates adjacent entries in _airbyte_meta.changes.
            val separatorBytes = if (hasExistingChanges || changes.isNotEmpty()) 1L else 0L
            val bytesSaved = field.size - field.nullSize - utf8Bytes(changeJson) - separatorBytes
            if (bytesSaved <= 0) continue

            changes.add(change)
            remaining -= bytesSaved
            if (remaining <= budgetBytes) return changes
        }
        if (dedupeFields.isNotEmpty()) {
            throw ConfigErrorException(
                "Stream ${stream.mappedDescriptor.toPrettyString()} has a row that is too large for BigQuery's 100 MB row limit, even with its other large fields set to null. " +
                    "Its primary key and cursor (${dedupeFields.joinToString()}) can't be set to null because deduplication depends on them. " +
                    "Choose a smaller primary key or cursor, or use a sync mode without deduplication.",
            )
        }
        error("BigQuery row exceeds the size limit even with oversized fields set to null.")
    }

    /**
     * The MERGE matches rows on the primary key, treating nulls as equal, and orders them by the
     * cursor. Nulling either one could overwrite or drop rows. Other sync modes use neither.
     */
    private fun dedupeFields(stream: DestinationStream): Set<String> =
        when (val importType = stream.importType) {
            is Dedupe ->
                (importType.primaryKey.map { it.first() } + importType.cursor.take(1)).toSet()
            else -> emptySet()
        }

    fun fits(rowBytes: Long): Boolean = rowBytes <= budgetBytes

    /**
     * BigQuery counts the raw values of a CSV row. The quotes that CSV adds and doubles don't count
     * towards its limit.
     */
    fun csvChanges(
        stream: DestinationStream,
        row: List<Any>,
        columns: List<String>,
        dataColumns: Set<String>,
        hasExistingChanges: Boolean,
    ): List<Meta.Change> {
        val rowBytes = row.sumOf { utf8Bytes(it.toString()) }
        if (rowBytes <= budgetBytes) return emptyList()

        val nullBytes = utf8Bytes(BigQueryConsts.NULL_MARKER)
        val fields =
            columns
                .zip(row)
                .filter { (column, value) ->
                    column in dataColumns && value != BigQueryConsts.NULL_MARKER
                }
                .map { (column, value) -> Field(column, utf8Bytes(value.toString()), nullBytes) }
        return changes(stream, rowBytes, fields, hasExistingChanges)
    }

    companion object {
        // JsonNode.toString() uses Jackson's default number formatting for raw protobuf JSON.
        private val rawJsonWriter = JsonMapper.builder().build().writer()

        fun jsonFieldBytes(name: String, valueBytes: Long): Long =
            jsonStringBytes(name) + 2 + valueBytes

        fun jsonValueBytes(value: Any?): Long =
            when (value) {
                null -> 4
                is String -> jsonStringBytes(value)
                is StringValue -> jsonStringBytes(value.value)
                else -> {
                    val counter = Utf8CountingWriter()
                    if (value is JsonNode) rawJsonWriter.writeValue(counter, value)
                    else Jsons.writeValue(counter, value)
                    counter.size
                }
            }

        fun jsonStringBytes(value: String): Long = 2 + utf8Bytes(value, jsonString = true)

        fun utf8Bytes(value: String, jsonString: Boolean = false): Long {
            var bytes = 0L
            var index = 0
            while (index < value.length) {
                val ch = value[index++]
                bytes +=
                    when {
                        jsonString && (ch == '"' || ch == '\\' || ch in "\b\t\n\u000C\r") -> 2
                        jsonString && ch < ' ' -> 6
                        ch.code <= 0x7F -> 1
                        ch.code <= 0x7FF -> 2
                        ch.isHighSurrogate() &&
                            index < value.length &&
                            value[index].isLowSurrogate() -> {
                            index++
                            4
                        }
                        else -> 3
                    }
            }
            return bytes
        }
    }

    // Keep a small row for reuse. Once the buffer fills, only count bytes until the row ends.
    class Utf8CountingWriter(private val bufferLimit: Int = 0) : Writer() {
        private var buffer = if (bufferLimit > 0) StringBuilder() else null
        val bufferedJson: String?
            get() = buffer?.toString()

        private var bytes = 0L
        private var highSurrogate = false
        val size: Long
            get() = bytes + if (highSurrogate) 3 else 0

        private fun bufferFor(length: Int): StringBuilder? {
            val current = buffer ?: return null
            if (length <= bufferLimit - current.length) return current
            buffer = null
            return null
        }

        override fun write(chars: CharArray, offset: Int, length: Int) {
            bufferFor(length)?.append(chars, offset, length)
            for (index in offset until offset + length) count(chars[index])
        }

        override fun write(value: String, offset: Int, length: Int) {
            bufferFor(length)?.append(value, offset, offset + length)
            for (index in offset until offset + length) count(value[index])
        }

        private fun count(ch: Char) {
            if (highSurrogate) {
                highSurrogate = false
                if (ch.isLowSurrogate()) {
                    bytes += 4
                    return
                }
                bytes += 3
            }
            highSurrogate = ch.isHighSurrogate()
            bytes +=
                when {
                    highSurrogate -> 0
                    ch.code <= 0x7F -> 1
                    ch.code <= 0x7FF -> 2
                    else -> 3
                }
        }

        override fun flush() = Unit

        override fun close() = Unit
    }
}
