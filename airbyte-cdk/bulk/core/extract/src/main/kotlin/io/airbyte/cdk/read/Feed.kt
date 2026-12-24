/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.read

import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.discover.DataOrMetaField
import io.airbyte.cdk.discover.EmittedField

/**
 * [Feed] identifies part of the data consumed during a READ operation.
 *
 * It's either one of the configured streams in the catalog, or some kind of global data feed
 * comprising records for multiple streams, as is the case in database CDC.
 */
sealed interface Feed {
    val label: String
}

/** Acts as a key for Airbyte STATE messages of type GLOBAL. */
data class Global(
    val streams: List<Stream>,
) : Feed {
    override val label: String
        get() = "global"
}

/**
 * Acts as a key for Airbyte STATE messages of type STREAM.
 *
 * Roughly equivalent to a [io.airbyte.protocol.models.v0.ConfiguredAirbyteStream].
 */
data class Stream(
    val id: StreamIdentifier,
    val schema: Set<DataOrMetaField>,
    val configuredSyncMode: ConfiguredSyncMode,
    val configuredPrimaryKey: List<EmittedField>?,
    val configuredCursor: DataOrMetaField?,
    /**
     * The meta columns listed in the configured catalog of this stream, in either sync mode. They
     * are not columns of the table, hence not in [schema], unless [StateManagerFactory] adds them
     * there for a [Global] feed.
     */
    val configuredMetaFields: Set<DataOrMetaField> = emptySet(),
) : Feed {
    val name: String
        get() = id.name

    val namespace: String?
        get() = id.namespace

    override val label: String
        get() = id.toString()

    val fields: List<EmittedField>
        get() = schema.filterIsInstance<EmittedField>()

    /**
     * The fields of every record sent over a socket: [schema] and whichever [configuredMetaFields]
     * it lacks. This has to match the configured catalog, because the destination finds the values
     * of a protobuf record by their position in the sorted list of the catalog's columns.
     *
     * This is computed on every call: call it once per consumer, not once per record.
     */
    internal val socketRecordFields: Set<DataOrMetaField>
        get() {
            val schemaIDs: Set<String> = schema.map { it.id }.toSet()
            return schema + configuredMetaFields.filterNot { it.id in schemaIDs }
        }
}

/** List of [Stream]s this [Feed] emits records for. */
val Feed.streams
    get() =
        when (this) {
            is Global -> streams
            is Stream -> listOf(this)
        }
