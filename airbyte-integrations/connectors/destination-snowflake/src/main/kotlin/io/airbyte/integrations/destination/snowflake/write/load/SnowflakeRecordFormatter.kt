/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.write.load

import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.csv.toCsvValue
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_EXTRACTED_AT
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_GENERATION_ID
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_LOADED_AT
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_META
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_RAW_ID
import io.airbyte.cdk.load.schema.model.ColumnSchema
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.integrations.destination.snowflake.sql.SnowflakeDataType

interface SnowflakeRecordFormatter {
    fun format(record: Map<String, AirbyteValue>, columnSchema: ColumnSchema): List<String?>
}

class SnowflakeSchemaRecordFormatter(private val preserveEmptyStrings: Boolean = false) :
    SnowflakeRecordFormatter {
    override fun format(
        record: Map<String, AirbyteValue>,
        columnSchema: ColumnSchema,
    ): List<String?> {
        val result = mutableListOf<String?>()

        // WARNING:  MUST match the order defined in SnowflakeColumnManager#getTableColumnNames
        //
        // Why don't we just use that here? Well, unlike the user fields, the meta fields on the
        // record are not munged for the destination. So we must access the values for those columns
        // using the original lowercase meta key.
        result.add(record[COLUMN_NAME_AB_RAW_ID].toCsvField())
        result.add(record[COLUMN_NAME_AB_EXTRACTED_AT].toCsvField())
        result.add(record[COLUMN_NAME_AB_META].toCsvField())
        result.add(record[COLUMN_NAME_AB_GENERATION_ID].toCsvField())

        // Add user columns from the final schema. Only VARCHAR can load an empty string: COPY
        // fails on "" for the other types.
        columnSchema.finalSchema.forEach { (columnName, columnType) ->
            val keepEmpty =
                preserveEmptyStrings && columnType.type == SnowflakeDataType.VARCHAR.typeName
            result.add(record[columnName].toCsvField(keepEmpty))
        }

        return result
    }
}

class SnowflakeRawRecordFormatter : SnowflakeRecordFormatter {

    override fun format(
        record: Map<String, AirbyteValue>,
        columnSchema: ColumnSchema,
    ): List<String?> = toOutputRecord(record.toMutableMap())

    private fun toOutputRecord(record: MutableMap<String, AirbyteValue>): List<String?> {
        val outputRecord = mutableListOf<String?>()
        val mutableRecord = record.toMutableMap()

        // Add meta columns in order (except _airbyte_data which we handle specially)
        outputRecord.add(mutableRecord.remove(COLUMN_NAME_AB_RAW_ID).toCsvField())
        outputRecord.add(mutableRecord.remove(COLUMN_NAME_AB_EXTRACTED_AT).toCsvField())
        outputRecord.add(mutableRecord.remove(COLUMN_NAME_AB_META).toCsvField())
        outputRecord.add(mutableRecord.remove(COLUMN_NAME_AB_GENERATION_ID).toCsvField())
        outputRecord.add(mutableRecord.remove(COLUMN_NAME_AB_LOADED_AT).toCsvField())

        // Do not output null values in the JSON raw output
        val filteredRecord = mutableRecord.filter { (_, v) -> v !is NullValue }

        // Convert all the remaining columns to a JSON document stored in the "data" column
        outputRecord.add(Jsons.writeValueAsString(filteredRecord))

        return outputRecord
    }
}

/** A null field is loaded as NULL. An empty string is loaded as NULL too, unless [keepEmpty]. */
private fun AirbyteValue?.toCsvField(keepEmpty: Boolean = false): String? =
    when (this) {
        null,
        is NullValue -> null
        else -> toCsvValue().toString().takeUnless { it.isEmpty() && !keepEmpty }
    }
