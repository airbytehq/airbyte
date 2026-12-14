/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.schema

import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.integrations.destination.postgres.encryption.EncryptionPlan
import io.airbyte.integrations.destination.postgres.encryption.StorageEncoding
import io.airbyte.integrations.destination.postgres.encryption.StreamIdentity
import io.airbyte.integrations.destination.postgres.encryption.requireConfig
import io.airbyte.integrations.destination.postgres.sql.PostgresDataType

/** Rewrite storage only after the full source-aware plan was approved. */
class EncryptionSchemaRewriter {
    fun rewrite(
        stream: DestinationStream,
        plan: EncryptionPlan,
        discarded: Set<String> = emptySet(),
        rawTablesOnly: Boolean = false,
    ): DestinationStream {
        requireConfig(
            plan.identity ==
                StreamIdentity(stream.unmappedDescriptor.namespace, stream.unmappedDescriptor.name),
            "Encryption plan source mismatch",
        )
        requireConfig(
            plan.mappedIdentity ==
                StreamIdentity(stream.mappedDescriptor.namespace, stream.mappedDescriptor.name),
            "Encryption plan mapped identity mismatch",
        )
        val schema = stream.tableSchema.columnSchema
        val keysetColumn =
            io.airbyte.integrations.destination.postgres.encryption.TinkFieldEncryptor.KEYSET_COLUMN
        requireConfig(
            keysetColumn !in schema.inputSchema &&
                keysetColumn !in schema.inputToFinalColumnNames.values &&
                keysetColumn !in schema.finalSchema,
            "Source column collides with reserved encrypted keyset metadata",
        )
        if (rawTablesOnly) {
            requireConfig(
                schema.finalSchema ==
                    mapOf("_airbyte_data" to ColumnType(PostgresDataType.JSONB.typeName, false)),
                "Encrypted raw mode requires the raw JSONB storage schema",
            )
            requireConfig(
                schema.inputToFinalColumnNames.all { (source, target) -> source == target } &&
                    schema.inputSchema.keys.none {
                        io.airbyte.integrations.destination.postgres.encryption.isOperationalField(
                            it,
                        )
                    },
                "Encrypted raw mode requires original field names without operational collisions",
            )
            return stream.copy(
                tableSchema =
                    stream.tableSchema.copy(
                        columnSchema =
                            schema.copy(
                                finalSchema =
                                    schema.finalSchema +
                                        (keysetColumn to
                                            ColumnType(PostgresDataType.BYTEA.typeName, true)),
                            ),
                    ),
            )
        }
        val output = schema.finalSchema.toMutableMap()
        output[keysetColumn] = ColumnType(PostgresDataType.BYTEA.typeName, true)
        // Discard retains the physical column for compatibility but always writes SQL NULL.
        // Input nullability stays unchanged; a discarded NOT NULL source cannot require DB data.
        discarded.forEach { source ->
            val column = schema.inputToFinalColumnNames.getValue(source)
            output[column] = output.getValue(column).copy(nullable = true)
        }
        plan.fields.forEach { field ->
            requireConfig(
                schema.inputToFinalColumnNames[field.path.segments.first()] == field.columnName,
                "Encryption final column mapping mismatch",
            )
            val column = output[field.columnName]
            requireConfig(column != null, "Encrypted column does not exist in storage schema")
            when (field.storage) {
                StorageEncoding.BYTEA -> {
                    requireConfig(field.path.segments.size == 1, "BYTEA requires a whole column")
                    output[field.columnName] =
                        ColumnType(PostgresDataType.BYTEA.typeName, column!!.nullable)
                }
                StorageEncoding.JSONB_NODE ->
                    requireConfig(
                        column!!.type == PostgresDataType.JSONB.typeName,
                        "Nested encryption requires a JSONB parent",
                    )
            }
        }
        return stream.copy(
            tableSchema =
                stream.tableSchema.copy(columnSchema = schema.copy(finalSchema = output.toMap())),
        )
    }

    companion object {
        /** ALTER TYPE cannot encrypt/decrypt preexisting cells, regardless of connector mode. */
        fun validateTypeTransition(original: ColumnType, proposed: ColumnType) {
            val oldBytea = original.type.equals(PostgresDataType.BYTEA.typeName, ignoreCase = true)
            val newBytea = proposed.type.equals(PostgresDataType.BYTEA.typeName, ignoreCase = true)
            requireConfig(
                oldBytea == newBytea,
                "Cannot automatically migrate between BYTEA and cleartext; use a new table/resync or an approved migration",
            )
        }
    }
}
