/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.write.load

import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.DateValue
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.TimestampWithTimezoneValue
import io.airbyte.cdk.load.data.TimestampWithoutTimezoneValue
import io.airbyte.cdk.load.data.csv.toCsvValue
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.util.Jsons
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime

internal val RAW_META_COLUMNS =
    listOf(
        Meta.COLUMN_NAME_AB_EXTRACTED_AT,
        Meta.COLUMN_NAME_AB_META,
        Meta.COLUMN_NAME_AB_RAW_ID,
        Meta.COLUMN_NAME_AB_GENERATION_ID,
    )

interface PostgresRecordFormatter {
    fun format(record: Map<String, AirbyteValue>): List<Any>
}

private fun AirbyteValue?.toPostgresCsvValue(): Any =
    when (this) {
        is DateValue -> value.toPostgresDate()
        is TimestampWithTimezoneValue -> value.toPostgresTimestampWithTimezone()
        is TimestampWithoutTimezoneValue -> value.toPostgresTimestampWithoutTimezone()
        else -> toCsvValue()
    }

private fun Int.padded(width: Int): String = toString().padStart(width, '0')

private fun bcDate(year: Int, month: Int, day: Int): String =
    "${(1 - year).padded(4)}-${month.padded(2)}-${day.padded(2)}"

private fun LocalDate.toPostgresDate(): String =
    if (year > 0) {
        toString().removePrefix("+")
    } else {
        "${bcDate(year, monthValue, dayOfMonth)} BC"
    }

private fun LocalDateTime.toPostgresTimestampWithoutTimezone(): String =
    if (year > 0) {
        toString().removePrefix("+")
    } else {
        "${bcDate(year, monthValue, dayOfMonth)} ${toLocalTime()} BC"
    }

private fun OffsetDateTime.toPostgresTimestampWithTimezone(): String =
    if (year > 0) {
        toString().removePrefix("+")
    } else {
        "${bcDate(year, monthValue, dayOfMonth)} ${toLocalTime()} BC $offset"
    }

class PostgresSchemaRecordFormatter(
    private val columns: List<String>,
) : PostgresRecordFormatter {
    override fun format(record: Map<String, AirbyteValue>): List<Any> = columns.map { columnName ->
        if (record.containsKey(columnName)) {
            record[columnName].toPostgresCsvValue()
        } else {
            ""
        }
    }
}

class PostgresRawRecordFormatter(
    private val columns: List<String>,
) : PostgresRecordFormatter {

    override fun format(record: Map<String, AirbyteValue>): List<Any> =
        toOutputRecord(record.toMutableMap())

    private fun toOutputRecord(record: MutableMap<String, AirbyteValue>): List<Any> {
        val outputRecord = mutableListOf<Any>()

        // Do not output null values in the JSON raw output
        val filteredRecord = record.filter { (k, v) ->
            v !is NullValue && !RAW_META_COLUMNS.contains(k)
        }
        val jsonData = Jsons.writeValueAsString(filteredRecord)

        // Iterate through columns in the exact order they appear in the table
        columns.forEach { column ->
            when (column) {
                Meta.COLUMN_NAME_AB_RAW_ID,
                Meta.COLUMN_NAME_AB_EXTRACTED_AT,
                Meta.COLUMN_NAME_AB_META,
                Meta.COLUMN_NAME_AB_GENERATION_ID -> {
                    // Extract metadata columns from the record
                    val extractedValue = record[column]
                    outputRecord.add(extractedValue?.toCsvValue() ?: "")
                }
                Meta.COLUMN_NAME_AB_LOADED_AT -> {
                    // _airbyte_loaded_at is nullable and not set during initial insert
                    outputRecord.add("")
                }
                Meta.COLUMN_NAME_DATA -> {
                    // _airbyte_data contains the JSON representation of the data
                    outputRecord.add(jsonData)
                }
                else -> {
                    // This shouldn't happen in raw mode, but handle it gracefully
                    outputRecord.add("")
                }
            }
        }

        return outputRecord
    }
}
