/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.formatter

import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.cdk.load.util.serializeToString
import io.airbyte.integrations.destination.bigquery.BigQueryConsts
import io.airbyte.protocol.models.v0.AirbyteRecordMessageMetaChange.Change
import io.airbyte.protocol.models.v0.AirbyteRecordMessageMetaChange.Reason
import java.io.Writer

internal const val BIGQUERY_ROW_BUDGET_BYTES = 90_000_000L

internal class BigQueryRowSizeLimiter(private val budgetBytes: Long) {
    data class Field(val name: String, val size: Long, val nullSize: Long)

    fun changes(
        rowBytes: Long,
        fields: List<Field>,
        csv: Boolean = false,
    ): List<Meta.Change> {
        if (rowBytes <= budgetBytes) return emptyList()

        var remaining = rowBytes
        val changes = mutableListOf<Meta.Change>()
        for (field in fields.sortedByDescending { it.size }) {
            val change =
                Meta.Change(field.name, Change.NULLED, Reason.DESTINATION_RECORD_SIZE_LIMITATION)
            val changeJson =
                mapOf(
                        "field" to change.field,
                        "change" to change.change.name,
                        "reason" to change.reason.name,
                    )
                    .serializeToString()
            val changeBytes = if (csv) csvCellBytes(changeJson) - 2 else utf8Bytes(changeJson)
            val bytesSaved = field.size - field.nullSize - changeBytes - 1
            if (bytesSaved <= 0) continue

            changes.add(change)
            remaining -= bytesSaved
            if (remaining <= budgetBytes) return changes
        }
        error("BigQuery row exceeds the size limit even with oversized fields set to null.")
    }

    fun csvChanges(
        row: List<Any>,
        columns: List<String>,
        dataColumns: Set<String>,
    ): List<Meta.Change> {
        val fields = mutableListOf<Field>()
        var rowBytes = row.size + 1L
        for ((index, value) in row.withIndex()) {
            val bytes = csvCellBytes(value)
            rowBytes += bytes
            val column = columns[index]
            if (column in dataColumns && value != BigQueryConsts.NULL_MARKER) {
                fields.add(Field(column, bytes, csvCellBytes(BigQueryConsts.NULL_MARKER)))
            }
        }
        return changes(rowBytes, fields, csv = true)
    }

    companion object {
        fun jsonFieldBytes(name: String, valueBytes: Long): Long =
            jsonStringBytes(name) + 2 + valueBytes

        fun jsonValueBytes(value: Any?): Long =
            when (value) {
                null -> 4
                is String -> jsonStringBytes(value)
                is StringValue -> jsonStringBytes(value.value)
                else -> {
                    val counter = Utf8CountingWriter()
                    Jsons.writeValue(counter, value)
                    counter.size
                }
            }

        fun jsonStringBytes(value: String): Long = 2 + utf8Bytes(value, jsonString = true)

        private fun csvCellBytes(value: Any): Long =
            if (value is Number) {
                utf8Bytes(value.toString())
            } else {
                2 + utf8Bytes(value.toString(), csvCell = true)
            }

        fun utf8Bytes(value: String, jsonString: Boolean = false, csvCell: Boolean = false): Long {
            var bytes = 0L
            var index = 0
            while (index < value.length) {
                val ch = value[index++]
                bytes +=
                    when {
                        ch == '"' && (jsonString || csvCell) -> 2
                        jsonString && (ch == '\\' || ch in "\b\t\n\u000C\r") -> 2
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

    private class Utf8CountingWriter : Writer() {
        private var bytes = 0L
        private var highSurrogate = false
        val size: Long
            get() = bytes + if (highSurrogate) 3 else 0

        override fun write(chars: CharArray, offset: Int, length: Int) {
            for (index in offset until offset + length) count(chars[index])
        }

        override fun write(value: String, offset: Int, length: Int) {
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
