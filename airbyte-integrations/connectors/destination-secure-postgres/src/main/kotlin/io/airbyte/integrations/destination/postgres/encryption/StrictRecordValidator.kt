/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.load.data.*

/** Catalog-level checks only. Dynamic descendants are handled by policy traversal before writes. */
class StrictRecordValidator(private val schema: Map<String, FieldType>) {
    fun validate(record: ObjectNode) {
        requireConfig(
            record.properties().all { (name, _) -> name in schema },
            "Record contains a column outside the catalog",
        )
        schema.forEach { (name, source) ->
            val node = record[name]
            if (node == null || node.isNull) {
                requireConfig(source.nullable, "Required source value is missing or null")
            } else {
                EncryptionPolicyResolver.logicalType(source.type)?.let { type ->
                    validateNode(node, type)
                }
            }
        }
    }

    companion object {
        fun validateNode(node: JsonNode, type: LogicalType) {
            val matches =
                when (type) {
                    LogicalType.STRING,
                    LogicalType.DATE,
                    LogicalType.TIME_LOCAL,
                    LogicalType.TIME_TZ,
                    LogicalType.TIMESTAMP_LOCAL,
                    LogicalType.TIMESTAMP_TZ -> node.isTextual
                    LogicalType.INTEGER -> node.isIntegralNumber
                    LogicalType.DECIMAL -> node.isNumber
                    LogicalType.BOOLEAN -> node.isBoolean
                    LogicalType.JSON -> node.isObject || node.isArray
                    LogicalType.BINARY -> false
                }
            requireConfig(matches, "Record value differs from catalog logical type")
        }
    }
}
