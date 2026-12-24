/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.util.Jsons

/**
 * The way out when changes are lost. The records have to be removed, because the source never reads
 * the deletes made before the refresh.
 */
internal const val REFRESH_STREAM: String =
    "Refresh the stream and remove its existing records to read the whole table again."

/**
 * The state of a stream which is synced with Change Tracking. All the changes up to [changeVersion]
 * have been read or, while a snapshot is running, are in the part of the table which is still to be
 * read. A snapshot is running when [pkName] is set. It has the table up to [pkValue], or nothing
 * yet when that is null.
 */
data class MsSqlServerChangeTrackingStateValue(
    @JsonProperty("version") val version: Int = MsSqlServerJdbcStreamStateValue.CURRENT_VERSION,
    @JsonProperty("state_type") val stateType: String = StateType.CHANGE_TRACKING.stateType,
    @JsonProperty("change_version", required = true) val changeVersion: Long,
    @JsonProperty("pk_name") val pkName: String? = null,
    @JsonProperty("pk_val") val pkValue: JsonNode? = null,
    @JsonProperty("schema", required = true) val schema: ChangeTrackingSchema,
) {
    fun toOpaqueStateValue(): OpaqueStateValue = Jsons.valueToTree(this)

    companion object {
        /** The second one is from the old CDK's connector. */
        private val FULL_REFRESH_STATE_TYPES: Set<String> =
            setOf(StateType.PRIMARY_KEY.stateType, "ordered_column")

        /**
         * Returns null when there is nothing to resume from. An empty object is what the CDK writes
         * for a stream without a checkpoint. Anything else which isn't the state of this method is
         * an error, because a cold start would silently miss the rows deleted in the meantime.
         */
        fun parse(
            stream: StreamIdentifier,
            state: OpaqueStateValue?,
        ): MsSqlServerChangeTrackingStateValue? {
            if (state == null || state.isNull || (state.isObject && state.isEmpty)) return null
            if (state["state_type"]?.asText() != StateType.CHANGE_TRACKING.stateType) {
                // An unfinished first sync with a cursor column has the cursor in
                // incremental_state.
                val isFullRefresh: Boolean =
                    state["state_type"]?.asText() in FULL_REFRESH_STATE_TYPES &&
                        !state.hasNonNull("incremental_state")
                val origin: String =
                    if (isFullRefresh) {
                        "a full refresh. This happens when the sync mode was changed from full " +
                            "refresh to incremental."
                    } else {
                        "a sync with a cursor column. This happens when the update method was " +
                            "changed or when Change Tracking was enabled on the table."
                    }
                throw ConfigErrorException(
                    "Stream '$stream' is configured to use Change Tracking, but its saved state " +
                        "comes from $origin $REFRESH_STREAM",
                )
            }
            return try {
                val value: MsSqlServerChangeTrackingStateValue =
                    Jsons.treeToValue(state, MsSqlServerChangeTrackingStateValue::class.java)
                require(value.changeVersion >= 0) { "negative change version" }
                val pkValue: JsonNode? = value.pkValue?.takeUnless { it.isNull }
                // The rest of the table would be skipped.
                require(value.pkName != null || pkValue == null) { "no pk_name" }
                value.copy(pkValue = pkValue)
            } catch (e: Exception) {
                throw ConfigErrorException(
                    "The saved Change Tracking state of stream '$stream' is not valid. " +
                        REFRESH_STREAM,
                    e,
                )
            }
        }
    }
}

/**
 * What identifies the table and its change data, and which columns are synced. The rows which were
 * already sent all have these columns, with the values of these types.
 */
data class ChangeTrackingSchema(
    @JsonProperty("object_id", required = true) val objectId: Int,
    @JsonProperty("side_table_id", required = true) val sideTableId: Int,
    @JsonProperty("begin_version", required = true) val beginVersion: Long,
    @JsonProperty("columns", required = true) val columns: List<Column>,
) {
    data class Column(
        /** Stays the same when the column is renamed. */
        @JsonProperty("id", required = true) val id: Int,
        @JsonProperty("name", required = true) val name: String,
        /** With its length, or its precision and scale, for the types which have one. */
        @JsonProperty("type", required = true) val type: String,
    )

    /** Each one is described by a clause. */
    class Changes(
        /**
         * The rows which were already sent are not up to date. SQL Server doesn't track the changes
         * of a column, so the table must be read again.
         */
        val needRefresh: List<String>,
        val others: List<String>,
    )

    /** The order of the columns doesn't matter. */
    fun changesSince(saved: ChangeTrackingSchema): Changes {
        val needRefresh = mutableListOf<String>()
        val others = mutableListOf<String>()
        for (column in columns) {
            val sameId: Column? = saved.columns.find { it.id == column.id }
            when {
                sameId == null -> needRefresh += "column '${column.name}' was added or selected"
                sameId.name != column.name ->
                    needRefresh += "column '${sameId.name}' was renamed to '${column.name}'"
                sameId.type != column.type ->
                    (if (keepsValues(sameId.type, column.type)) others else needRefresh) +=
                        "column '${column.name}' was changed from ${sameId.type} to ${column.type}"
            }
        }
        for (column in saved.columns) {
            if (columns.none { it.id == column.id || it.name == column.name }) {
                others += "column '${column.name}' is not synced any more"
            }
        }
        return Changes(needRefresh, others)
    }

    companion object {
        /**
         * Each type can be changed to itself or a later one in its list without any effect on the
         * values, as long as its length or scale doesn't become smaller.
         */
        private val WIDENING_TYPES: List<List<String>> =
            listOf(
                listOf("tinyint", "smallint", "int", "bigint"),
                listOf("smallmoney", "money"),
                listOf("text", "varchar", "nvarchar"),
                listOf("ntext", "nvarchar"),
                listOf("image", "varbinary"),
                listOf("time"),
                listOf("datetime2"),
                listOf("datetimeoffset"),
            )

        /**
         * Whether the values in a column are still emitted in the same way after its type changed.
         * Others are rounded, padded, or have another Airbyte type. A shorter length cuts off
         * blanks or zeros at the end, and nothing else, because SQL Server refuses that.
         */
        private fun keepsValues(from: String, to: String): Boolean {
            val fromName: String = from.substringBefore('(')
            val toName: String = to.substringBefore('(')
            val fromLimit: Int = from.limit()
            val toLimit: Int = to.limit()
            if (toLimit < fromLimit) return false
            if (fromName in DECIMAL_TYPES && toName in DECIMAL_TYPES) {
                // An Airbyte integer or a number.
                return (toLimit == 0) == (fromLimit == 0)
            }
            return WIDENING_TYPES.any {
                fromName in it && it.indexOf(fromName) <= it.indexOf(toName)
            }
        }

        /** The length or the scale. There is none for `max` and for types without parameters. */
        private fun String.limit(): Int =
            substringAfter('(', "").removeSuffix(")").substringAfterLast(',').toIntOrNull()
                ?: Int.MAX_VALUE

        private val DECIMAL_TYPES: Set<String> = setOf("decimal", "numeric")
    }
}
