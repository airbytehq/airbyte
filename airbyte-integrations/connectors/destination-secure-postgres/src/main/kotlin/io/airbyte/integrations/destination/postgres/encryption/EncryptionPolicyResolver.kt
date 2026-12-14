/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.data.*

data class PlannedField(
    val path: JsonFieldPath,
    val fieldId: String,
    val columnName: String,
    val logicalType: LogicalType?,
    val nullable: Boolean,
    val storage: StorageEncoding,
)

data class EncryptionPlan(
    val identity: StreamIdentity,
    val mappedIdentity: StreamIdentity,
    val streamId: String,
    val datasetId: String,
    val profileId: String,
    val fields: List<PlannedField>,
    val jsonColumns: Set<String> = emptySet(),
)

/** Compile catalog + user policies once. No manifest, provider calls or per-record parsing. */
class EncryptionPolicyResolver(
    private val config: EncryptionSpecification,
    private val registry: ProfileRegistry,
) {
    init {
        config.validate()
        registry.validate()
        requireConfig(config.enabled, "Cannot compile disabled encryption")
        requireConfig(config.profileId in registry.profiles, "Unknown encryption profile")
    }

    fun compile(streams: List<DestinationStream>): Map<StreamIdentity, EncryptionPlan> {
        val originals = streams.map { StreamIdentity(it.unmappedNamespace, it.unmappedName) }
        val mapped = streams.map {
            StreamIdentity(it.mappedDescriptor.namespace, it.mappedDescriptor.name)
        }
        requireConfig(
            originals.distinct().size == streams.size && mapped.distinct().size == streams.size,
            "Duplicate source or mapped stream identities",
        )
        val policies = config.policies.associateBy { StreamIdentity(it.namespace, it.stream) }
        requireConfig(
            policies.keys == originals.toSet(),
            "Every catalog stream requires an explicit policy",
        )
        return streams.associate { stream ->
            val identity = StreamIdentity(stream.unmappedNamespace, stream.unmappedName)
            val policy = policies.getValue(identity)
            val input = stream.tableSchema.columnSchema.inputSchema
            val names = stream.tableSchema.columnSchema.inputToFinalColumnNames
            requireConfig(
                input.keys == names.keys && names.values.distinct().size == names.size,
                "Incomplete or colliding final column mapping",
            )
            val import = stream.tableSchema.importType
            val protected =
                if (import is Dedupe) import.primaryKey + listOf(import.cursor) else emptyList()
            val planned =
                policy.fields.map { field ->
                    val path = JsonFieldPath.parse(field.path)
                    protected
                        .filter { it.isNotEmpty() }
                        .forEach { key ->
                            requireConfig(
                                !path.overlaps(
                                    JsonFieldPath.parse("/" + key.joinToString("/") { escape(it) }),
                                ),
                                "Cannot encrypt a primary key, cursor, or their ancestor",
                            )
                        }
                    val root = input[path.segments.first()]
                    requireConfig(root != null, "Encryption column does not exist in catalog")
                    var resolved: FieldType? = root
                    path.segments.drop(1).forEach { segment ->
                        resolved =
                            when (val type = resolved?.type) {
                                is ObjectType -> {
                                    requireConfig(segment != "*", "Wildcard requires an array")
                                    type.properties[segment]
                                }
                                is ArrayType -> {
                                    requireConfig(
                                        segment == "*" || isIndex(segment),
                                        "Array path requires an index or wildcard",
                                    )
                                    type.items
                                }
                                ObjectTypeWithEmptySchema,
                                ObjectTypeWithoutSchema -> {
                                    requireConfig(segment != "*", "Wildcard requires an array")
                                    null
                                }
                                ArrayTypeWithoutSchema -> {
                                    requireConfig(
                                        segment == "*" || isIndex(segment),
                                        "Array path requires an index or wildcard",
                                    )
                                    null
                                }
                                null,
                                is UnknownType,
                                is UnionType -> null // Actual JSON determines dynamic descendants.
                                else ->
                                    throw io.airbyte.cdk.ConfigErrorException(
                                        "Cannot traverse a scalar catalog field",
                                    )
                            }
                    }
                    val logical = resolved?.let { logicalType(it.type) }
                    requireConfig(
                        path.segments.size > 1 || logical != null,
                        "Whole-column encryption requires an unambiguous catalog type",
                    )
                    PlannedField(
                        path,
                        field.fieldId,
                        names.getValue(path.segments.first()),
                        logical,
                        resolved?.nullable ?: true,
                        field.storage,
                    )
                }
            identity to
                EncryptionPlan(
                    identity,
                    StreamIdentity(stream.mappedDescriptor.namespace, stream.mappedDescriptor.name),
                    policy.streamId,
                    config.datasetId,
                    config.profileId,
                    planned,
                    input.filterValues { logicalType(it.type) == LogicalType.JSON }.keys,
                )
        }
    }

    companion object {
        fun isIndex(value: String) =
            Regex("0|[1-9][0-9]*").matches(value) && value.toIntOrNull() != null

        fun escape(value: String) = value.replace("~", "~0").replace("/", "~1")

        fun logicalType(type: AirbyteType): LogicalType? =
            when (type) {
                StringType -> LogicalType.STRING
                IntegerType -> LogicalType.INTEGER
                NumberType -> LogicalType.DECIMAL
                BooleanType -> LogicalType.BOOLEAN
                DateType -> LogicalType.DATE
                TimestampTypeWithTimezone -> LogicalType.TIMESTAMP_TZ
                TimestampTypeWithoutTimezone -> LogicalType.TIMESTAMP_LOCAL
                TimeTypeWithTimezone -> LogicalType.TIME_TZ
                TimeTypeWithoutTimezone -> LogicalType.TIME_LOCAL
                is ObjectType,
                ObjectTypeWithEmptySchema,
                ObjectTypeWithoutSchema,
                is ArrayType,
                ArrayTypeWithoutSchema -> LogicalType.JSON
                is UnionType,
                is UnknownType -> null
            }
    }
}
