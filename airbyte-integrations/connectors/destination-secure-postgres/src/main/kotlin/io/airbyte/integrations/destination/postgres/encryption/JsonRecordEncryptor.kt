/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.data.json.toAirbyteValue
import java.util.Base64

/** Called only after strict source validation. Never sends a protected JSON parent to coercion. */
class JsonRecordEncryptor(
    private val plan: EncryptionPlan,
    private val finalNames: Map<String, String>,
    private val rawTablesOnly: Boolean = false,
) {
    val hidden: Set<String> =
        plan.fields.map { it.path.segments.first() }.toSet() + plan.jsonColumns

    suspend fun transform(
        source: ObjectNode,
        rawId: String,
        encrypt: suspend (JsonNode, LogicalType, EncryptionContext) -> ByteArray,
    ): Map<String, AirbyteValue> {
        val result = linkedMapOf<String, AirbyteValue>()
        // Copy only the JSON parents being transformed. Source values remain untouched.
        val nestedParents =
            plan.jsonColumns +
                plan.fields
                    .filter { it.storage == StorageEncoding.JSONB_NODE }
                    .map { it.path.segments.first() }
        nestedParents.forEach { source[it]?.let(JsonTreePolicy::checkShape) }
        val trees = nestedParents.associateWith { source[it]?.deepCopy<JsonNode>() }
        var outputBytes = 0L
        var pendingJsonBytes = 0L
        fun account(bytes: Long) {
            outputBytes += bytes
            requireConfig(
                outputBytes <= 64L * 1024 * 1024,
                "Encrypted record exceeds protected output limit",
            )
        }
        val budget = JsonTreePolicy.Budget()
        for (field in plan.fields) {
            for (match in JsonTreePolicy.matches(source, field.path, budget)) {
                val node = match.node
                if (field.storage == StorageEncoding.BYTEA && node.isNull) {
                    result[field.columnName] = NullValue
                    continue
                }
                if (node.isNull) continue
                val logicalType = field.logicalType ?: JsonTreePolicy.type(node)
                StrictRecordValidator.validateNode(node, logicalType)
                val bytes =
                    encrypt(
                        node,
                        logicalType,
                        EncryptionContext(
                            plan.datasetId,
                            plan.streamId,
                            field.fieldId,
                            rawId,
                            if (rawTablesOnly || field.storage == StorageEncoding.JSONB_NODE)
                                match.pointer
                            else null,
                        ),
                    )
                if (field.storage == StorageEncoding.BYTEA) {
                    result[field.columnName] =
                        if (rawTablesOnly) {
                            val envelope =
                                StoredEncryptedFieldCodec.JSON_PREFIX +
                                    Base64.getEncoder().encodeToString(bytes)
                            account(envelope.length.toLong())
                            StringValue(envelope)
                        } else {
                            account(2L * bytes.size + 2L)
                            EncryptedBytea.toCsvValue(bytes)
                        }
                } else {
                    val envelope =
                        StoredEncryptedFieldCodec.JSON_PREFIX +
                            Base64.getEncoder().encodeToString(bytes)
                    pendingJsonBytes += envelope.length
                    requireConfig(
                        outputBytes + pendingJsonBytes <= 64L * 1024 * 1024,
                        "Encrypted record exceeds protected output limit",
                    )
                    replace(
                        trees.getValue(field.path.segments.first())!!,
                        match.segments.drop(1),
                        envelope,
                    )
                }
            }
        }
        trees
            .filterKeys { name ->
                plan.fields.none { it.path.segments.size == 1 && it.path.segments.first() == name }
            }
            .forEach { (name, node) ->
                if (node != null) {
                    val value =
                        if (node.isNull) NullValue
                        else {
                            validateJsonb(node)
                            val text = node.toString()
                            account(text.toByteArray(Charsets.UTF_8).size.toLong())
                            // Already validated JSON. Do not coerce ciphertext using the source
                            // leaf
                            // type.
                            if (rawTablesOnly) node.toAirbyteValue() else StringValue(text)
                        }
                    result[finalNames.getValue(name)] = value
                }
            }
        return result
    }

    private fun parent(root: JsonNode, segments: List<String>): JsonNode? {
        var current = root
        segments.dropLast(1).forEach { segment ->
            if (current.isNull || current.isMissingNode) return null
            current = if (current.isArray) current.path(segment.toInt()) else current.path(segment)
        }
        return current.takeUnless { it.isNull || it.isMissingNode }
    }

    private fun replace(root: JsonNode, segments: List<String>, value: String) {
        val parent = parent(root, segments) ?: return
        when (parent) {
            is ObjectNode -> parent.put(segments.last(), value)
            is ArrayNode -> parent.set(segments.last().toInt(), parent.textNode(value))
            else -> requireConfig(false, "Changed JSON structure before encryption")
        }
    }

    /** JSONB cannot preserve NUL or numbers outside PostgreSQL numeric's documented range. */
    private fun validateJsonb(
        node: JsonNode,
        depth: Int = 0,
        budget: JsonTreePolicy.Budget = JsonTreePolicy.Budget(),
    ) {
        budget.visit()
        requireConfig(depth <= JsonTreePolicy.MAX_DEPTH, "JSON nesting limit exceeded")
        when {
            node.isObject ->
                node.properties().forEach { (key, value) ->
                    requireConfig('\u0000' !in key, "Unsafe cleartext JSON key")
                    validateJsonb(value, depth + 1, budget)
                }
            node.isArray -> node.forEach { validateJsonb(it, depth + 1, budget) }
            node.isTextual ->
                requireConfig('\u0000' !in node.textValue(), "Unsafe cleartext JSON value")
            node.isNumber -> {
                val decimal = node.decimalValue().stripTrailingZeros()
                requireConfig(
                    decimal.precision().toLong() - decimal.scale().toLong() <= 131072L &&
                        decimal.scale() <= 16383,
                    "Cleartext JSON number exceeds PostgreSQL numeric range",
                )
            }
        }
    }
}
