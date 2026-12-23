/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.write.bulk_loader

import io.airbyte.cdk.load.data.ArrayType
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.data.TimeTypeWithTimezone
import io.airbyte.cdk.load.data.TimeTypeWithoutTimezone
import io.airbyte.cdk.load.data.TimestampTypeWithTimezone
import io.airbyte.cdk.load.data.TimestampTypeWithoutTimezone
import io.airbyte.cdk.load.data.UnionType
import io.airbyte.cdk.load.data.UnknownType
import io.airbyte.cdk.load.data.csv.toCsvValue
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.util.serializeToString
import io.airbyte.integrations.destination.bigquery.BigQueryConsts
import io.airbyte.integrations.destination.bigquery.formatter.BIGQUERY_ROW_BUDGET_BYTES
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRecordFormatter.Companion.formatTimeWithTimezone
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRecordFormatter.Companion.formatTimeWithoutTimezone
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRecordFormatter.Companion.formatTimestampWithTimezone
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRecordFormatter.Companion.formatTimestampWithoutTimezone
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRecordFormatter.Companion.validateAirbyteValue
import io.airbyte.integrations.destination.bigquery.formatter.BigQueryRowSizeLimiter
import io.airbyte.integrations.destination.bigquery.formatter.hasExistingChanges

class BigQueryCSVRowGenerator(rowBudgetBytes: Long = BIGQUERY_ROW_BUDGET_BYTES) {
    private val rowSizeLimiter = BigQueryRowSizeLimiter(rowBudgetBytes)

    fun generate(record: DestinationRecordRaw, schema: ObjectType): List<Any> {
        val enrichedRecord =
            record.asEnrichedDestinationRecordAirbyteValue(
                extractedAtAsTimestampWithTimezone = true,
                respectLegacyUnions = true,
            )

        enrichedRecord.declaredFields.values.forEach { value ->
            validateAirbyteValue(value)
            val actualValue = value.abValue
            if (actualValue is NullValue) {
                return@forEach
            }
            when (value.type) {
                is TimestampTypeWithTimezone ->
                    value.abValue = StringValue(formatTimestampWithTimezone(value))
                is TimestampTypeWithoutTimezone ->
                    value.abValue = StringValue(formatTimestampWithoutTimezone(value))
                is TimeTypeWithTimezone ->
                    value.abValue = StringValue(formatTimeWithTimezone(value))
                is TimeTypeWithoutTimezone ->
                    value.abValue = StringValue(formatTimeWithoutTimezone(value))

                // serialize complex types to string
                is ArrayType,
                is ObjectType,
                is UnknownType -> value.abValue = StringValue(actualValue.serializeToString())

                // non-legacy unions should be serialized.
                // But legacy unions are converted to an actual type by validateAirbyteValue(),
                // so leave them unchanged.
                is UnionType ->
                    if (!(value.type as UnionType).isLegacyUnion) {
                        value.abValue = StringValue(actualValue.serializeToString())
                    }
                else -> {}
            }
        }

        val values = enrichedRecord.allTypedFields
        val columns = schema.properties.keys.toList()
        val row = columns.map { column ->
            val value = values[column]
            if (value == null || value.abValue is NullValue) {
                BigQueryConsts.NULL_MARKER
            } else {
                value.abValue.toCsvValue()
            }
        }
        val changes =
            rowSizeLimiter.csvChanges(
                record.stream,
                row,
                columns,
                enrichedRecord.declaredFields.keys,
                enrichedRecord.hasExistingChanges(),
            )
        if (changes.isEmpty()) return row

        val limitedRow = row.toMutableList()
        for (change in changes) {
            enrichedRecord.declaredFields.getValue(change.field).nullify(change.reason)
            limitedRow[columns.indexOf(change.field)] = BigQueryConsts.NULL_MARKER
        }
        limitedRow[columns.indexOf(Meta.COLUMN_NAME_AB_META)] =
            enrichedRecord.airbyteMeta.abValue.toCsvValue()
        return limitedRow
    }
}
