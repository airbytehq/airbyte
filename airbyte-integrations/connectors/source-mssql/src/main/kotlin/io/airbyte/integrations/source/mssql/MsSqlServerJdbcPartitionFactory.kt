/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.discover.CommonMetaField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.JdbcFieldType
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.DefaultJdbcSharedState
import io.airbyte.cdk.read.DefaultJdbcStreamState
import io.airbyte.cdk.read.From
import io.airbyte.cdk.read.JdbcPartitionFactory
import io.airbyte.cdk.read.SelectColumnMaxValue
import io.airbyte.cdk.read.SelectQuerySpec
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.StreamFeedBootstrap
import io.airbyte.cdk.util.Jsons
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Primary
import jakarta.inject.Singleton
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.concurrent.ConcurrentHashMap

@Primary
@Singleton
open class MsSqlServerJdbcPartitionFactory(
    override val sharedState: DefaultJdbcSharedState,
    val selectQueryGenerator: MsSqlSourceOperations,
    val config: MsSqlServerSourceConfiguration,
    val metadataQuerierFactory: MsSqlSourceMetadataQuerier.Factory,
) :
    JdbcPartitionFactory<
        DefaultJdbcSharedState,
        MsSqlServerJdbcStreamState,
        MsSqlServerJdbcPartition,
    > {
    private val log = KotlinLogging.logger {}

    private val metadataQuerier: MsSqlSourceMetadataQuerier by lazy {
        metadataQuerierFactory.session(config) as MsSqlSourceMetadataQuerier
    }

    private val streamStates = ConcurrentHashMap<StreamIdentifier, MsSqlServerJdbcStreamState>()

    override fun streamState(streamFeedBootstrap: StreamFeedBootstrap): MsSqlServerJdbcStreamState =
        streamStates.getOrPut(streamFeedBootstrap.feed.id) {
            MsSqlServerJdbcStreamState(DefaultJdbcStreamState(sharedState, streamFeedBootstrap))
        }

    /** Detects if a stream corresponds to a SQL Server VIEW (vs a TABLE) */
    private fun isView(stream: Stream): Boolean {
        val tableName = metadataQuerier.findTableName(stream.id) ?: return false
        return tableName.type.equals("VIEW", ignoreCase = true)
    }

    /**
     * Returns the ordered column (from clustered index or PK) as a single-element list, or null if
     * no ordered column is available. This is used for resumable partitioning.
     */
    private fun getOrderedColumnAsList(stream: Stream): List<EmittedField>? {
        val orderedColumnName = metadataQuerier.getOrderedColumnForSync(stream.id) ?: return null
        val orderedColumn = stream.fields.find { it.id == orderedColumnName } ?: return null
        return listOf(orderedColumn)
    }

    protected open fun findPkUpperBound(stream: Stream): JsonNode {
        // find upper bound using maxPk query
        // Use the ordered column for sync (prefers clustered index for SQL Server performance)
        val orderedColumnName = metadataQuerier.getOrderedColumnForSync(stream.id)!!
        val orderedColumnForSync = stream.fields.find { it.id == orderedColumnName }!!

        val jdbcConnectionFactory = JdbcConnectionFactory(config)
        val from = From(stream.name, stream.namespace)
        val maxPkQuery = SelectQuerySpec(SelectColumnMaxValue(orderedColumnForSync), from)

        jdbcConnectionFactory.get().use { connection ->
            val stmt = connection.prepareStatement(selectQueryGenerator.generate(maxPkQuery).sql)
            val rs = stmt.executeQuery()

            if (rs.next()) {
                val jdbcFieldType = orderedColumnForSync.type as JdbcFieldType<*>
                val pkUpperBound: JsonNode = jdbcFieldType.get(rs, 1)
                return pkUpperBound
            } else {
                // Table might be empty thus there is no max PK value.
                return Jsons.nullNode()
            }
        }
    }

    private fun coldStart(streamState: MsSqlServerJdbcStreamState): MsSqlServerJdbcPartition {
        val stream: Stream = streamState.stream
        val isView = isView(stream)
        val orderedColumns = getOrderedColumnAsList(stream)

        log.info { "Starting cold start for ${stream.name}" }

        if (stream.configuredSyncMode == ConfiguredSyncMode.FULL_REFRESH) {
            // Views can't be sampled with TABLESAMPLE, so use non-resumable partitions
            // which skip the sampling step entirely
            if (isView || orderedColumns == null) {
                return MsSqlServerJdbcNonResumableSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                )
            }

            val upperBound = findPkUpperBound(stream)

            // A null upper bound from MAX(orderedColumn) means the table is empty.
            // Skip sampling and use a non-resumable partition to read the (empty) table in one
            // pass.
            if (upperBound.isNull) {
                log.info {
                    "Upper bound is null, indicating that the table is empty. Using non-resumable snapshot."
                }
                // Note: MsSqlServerJdbcNonResumableSnapshotPartition.completeState always emits
                // MsSqlServerJdbcStreamStateValue.snapshotCompleted, even in CDC (global) mode.
                // If a future change makes CDC empty tables emit a different sentinel, that check
                // will silently stop terminating round 2.
                return MsSqlServerJdbcNonResumableSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                )
            }

            return if (sharedState.configuration.global) {
                MsSqlServerJdbcCdcRfrSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    lowerBound = null,
                    upperBound = listOf(upperBound),
                )
            } else {
                MsSqlServerJdbcRfrSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    lowerBound = null,
                    upperBound = listOf(upperBound),
                )
            }
        }

        if (sharedState.configuration.global) {
            // CDC mode: try to use ordered column for resumable snapshots
            if (isView || orderedColumns == null) {
                return MsSqlServerJdbcNonResumableSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                )
            }
            return MsSqlServerJdbcCdcSnapshotPartition(
                selectQueryGenerator,
                streamState,
                orderedColumns,
                lowerBound = null,
            )
        }

        val cursorChosenFromCatalog: EmittedField =
            stream.configuredCursor as? EmittedField ?: throw ConfigErrorException("no cursor")

        // Calculate cutoff time for cursor if exclude today's data is enabled
        val cursorCutoffTime = getCursorCutoffTime(cursorChosenFromCatalog)

        // Views can't be sampled with TABLESAMPLE, so use non-resumable partitions
        // which skip the sampling step entirely
        if (isView || orderedColumns == null) {
            return MsSqlServerJdbcNonResumableSnapshotWithCursorPartition(
                selectQueryGenerator,
                streamState,
                cursorChosenFromCatalog,
                cursorCutoffTime = cursorCutoffTime,
            )
        }

        return MsSqlServerJdbcSnapshotWithCursorPartition(
            selectQueryGenerator,
            streamState,
            orderedColumns,
            lowerBound = null,
            cursorChosenFromCatalog,
            cursorUpperBound = null,
            cursorCutoffTime = cursorCutoffTime,
        )
    }

    /**
     * Flowchart:
     * 1. If the input state is null or an empty object `{}` - using coldstart.
     *
     * ```
     *    a. If it's global but without PK, use non-resumable snapshot.
     *    b. If it's global with PK, use CDC snapshot.
     *    c. If it's not global, use snapshot with cursor.
     * ```
     * 2. If the input state is not null -
     *
     * ```
     *    a. If it's in global mode:
     *       i. JdbcPartitionFactory handles the initial CDC snapshot phase (resuming incomplete snapshots)
     *       ii. CdcPartitionsCreator (in CDK) handles CDC incremental reads after snapshot completes
     *    b. If it's cursor based, it could be either in PK read phase (initial read) or
     *       cursor read phase (incremental read). This is determined by checking if pk_name is set.
     *      i. In PK read phase (pk_name != null), use snapshot with cursor. If no PKs were found,
     *         use non-resumable snapshot with cursor.
     *      ii. In cursor read phase (pk_name == null), use cursor incremental.
     * ```
     */
    override fun create(streamFeedBootstrap: StreamFeedBootstrap): MsSqlServerJdbcPartition? {
        val stream: Stream = streamFeedBootstrap.feed
        val streamState: MsSqlServerJdbcStreamState = streamState(streamFeedBootstrap)
        val opaqueStateValue: OpaqueStateValue? = streamFeedBootstrap.currentState

        val isFullRefresh: Boolean = stream.configuredSyncMode == ConfiguredSyncMode.FULL_REFRESH
        val stateType: String? = opaqueStateValue?.get("state_type")?.textValue()
        if (stateType != null && !StateType.isKnown(stateType)) {
            throw ConfigErrorException(
                "The saved state of stream '${stream.id}' has the type '$stateType', which this " +
                    "version of the connector does not know. This happens when the state was " +
                    "saved by a newer version. Upgrade the connector, or refresh the stream " +
                    "and remove its existing records.",
            )
        }
        // A tracked table. The others have a cursor column, like without Change Tracking.
        if (
            selectQueryGenerator.isChangeTracking &&
                !isFullRefresh &&
                stream.configuredCursor !is EmittedField
        ) {
            return createForTrackedTable(streamState)
        }
        if (stateType == StateType.CHANGE_TRACKING.stateType) {
            // Below, it would be taken for the state of a cursor column which has the same keys.
            if (!isFullRefresh) throw unexpectedChangeTrackingState(stream)
            log.info {
                "The saved state of stream '${stream.id}' comes from an incremental sync with " +
                    "Change Tracking. It is not used by a full refresh, which starts from the " +
                    "beginning."
            }
            return coldStart(streamState)
        }

        // An empty table or table with all NULL cursor values will be marked as a nullNode.
        // This prevents repeated attempts to read it
        if (opaqueStateValue?.isNull == true) {
            return null
        }

        // The CDK emits an empty object as the placeholder state for a stream that has not
        // checkpointed yet; it carries no resume point, so treat it like no state at all.
        if (opaqueStateValue == null || (opaqueStateValue.isObject && opaqueStateValue.isEmpty)) {
            return coldStart(streamState)
        }

        val isCursorBased: Boolean = !sharedState.configuration.global
        val isView = isView(stream)
        val orderedColumns = getOrderedColumnAsList(stream)

        // Two full-refresh cases need special handling:
        // 1. View / no ordered column - call handleFullRefreshWithoutPk(), which builds
        //    a non-resumable partition (or returns null if a previous run already completed).
        // 2. snapshotCompleted state - a previous run finished a non-resumable snapshot for
        //    this stream (e.g. an empty-PK table from coldStart). Nothing more to read.
        if (stream.configuredSyncMode == ConfiguredSyncMode.FULL_REFRESH) {
            if (isView || orderedColumns == null) {
                return handleFullRefreshWithoutPk(streamState)
            }
            if (opaqueStateValue == MsSqlServerJdbcStreamStateValue.snapshotCompleted) {
                log.info { "Snapshot already complete for stream ${stream.name}, nothing to sync" }
                return null
            }
        }

        // CDC sync
        if (!isCursorBased) {
            val sv: MsSqlServerCdcInitialSnapshotStateValue =
                Jsons.treeToValue(
                    opaqueStateValue,
                    MsSqlServerCdcInitialSnapshotStateValue::class.java,
                )

            if (stream.configuredSyncMode == ConfiguredSyncMode.FULL_REFRESH) {
                val upperBound = findPkUpperBound(stream)
                if (sv.pkVal == upperBound.asText()) {
                    return null
                }
                val pkLowerBound: JsonNode =
                    stateValueToJsonNode(orderedColumns!!.first(), sv.pkVal)

                return MsSqlServerJdbcCdcRfrSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    lowerBound = if (pkLowerBound.isNull) null else listOf(pkLowerBound),
                    upperBound = listOf(upperBound),
                )
            }

            if (sv.pkName == null) {
                // This indicates initial snapshot has been completed. CDC snapshot will be handled
                // by CDCPartitionFactory.
                // Nothing to do here.
                return null
            } else {
                // This branch indicates snapshot is incomplete. We need to resume based on previous
                // snapshot state.
                // Views cannot use TABLESAMPLE, so use non-resumable partitions
                if (isView || orderedColumns == null) {
                    log.warn {
                        "Stream ${stream.name} ${if (isView) "is a view" else "has no PK or clustered index"}. Using non-resumable CDC snapshot."
                    }
                    return MsSqlServerJdbcNonResumableSnapshotPartition(
                        selectQueryGenerator,
                        streamState,
                    )
                }
                val pkLowerBound: JsonNode = stateValueToJsonNode(orderedColumns.first(), sv.pkVal)

                return MsSqlServerJdbcCdcSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    listOf(pkLowerBound),
                )
            }
        } else { // Cursor-based sync
            val sv: MsSqlServerJdbcStreamStateValue =
                MsSqlServerStateMigration.parseStateValue(opaqueStateValue)
                    ?: run {
                        log.warn {
                            "Unrecognized state for stream ${stream.name}, resetting stream and starting from scratch"
                        }
                        streamState.reset()
                        return coldStart(streamState)
                    }

            if (stream.configuredSyncMode == ConfiguredSyncMode.FULL_REFRESH) {
                val upperBound = findPkUpperBound(stream)
                val pkLowerBound: JsonNode =
                    extractPkLowerBound(sv.pkValue, orderedColumns!!.first())

                if (!pkLowerBound.isNull && areValuesEqual(pkLowerBound, upperBound)) {
                    return null
                }

                return MsSqlServerJdbcRfrSnapshotPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    lowerBound = if (pkLowerBound.isNull) null else listOf(pkLowerBound),
                    upperBound = listOf(upperBound),
                )
            }

            // Resume from full refresh
            if (sv.pkName != null) {
                // Still in snapshot phase (PK read)
                val cursorChosenFromCatalog: EmittedField =
                    stream.configuredCursor as? EmittedField
                        ?: throw ConfigErrorException("no cursor")

                // Views can't be sampled with TABLESAMPLE, so use non-resumable partitions
                if (isView(stream) || orderedColumns == null) {
                    return MsSqlServerJdbcNonResumableSnapshotWithCursorPartition(
                        selectQueryGenerator,
                        streamState,
                        cursorChosenFromCatalog,
                        cursorCutoffTime = getCursorCutoffTime(cursorChosenFromCatalog),
                    )
                }

                val pkLowerBound: JsonNode = extractPkLowerBound(sv.pkValue, orderedColumns.first())

                // Still in primary_key read phase (snapshot with cursor)
                return MsSqlServerJdbcSnapshotWithCursorPartition(
                    selectQueryGenerator,
                    streamState,
                    orderedColumns,
                    lowerBound = listOf(pkLowerBound),
                    cursorChosenFromCatalog,
                    cursorUpperBound = null,
                    cursorCutoffTime = getCursorCutoffTime(cursorChosenFromCatalog),
                )
            }
            if (sv.cursorField.isEmpty()) {
                // Empty cursor_field means the state was Jsons.nullNode() (emitted when cursor is
                // NULL).
                // This indicates the sync already completed in the previous run.
                log.info {
                    "State has empty cursor_field for stream ${stream.name}, sync already complete"
                }
                return null
            }

            // Cursor read phase (incremental read)
            val cursor: EmittedField? = stream.fields.find { it.id == sv.cursorField.first() }
            if (cursor == null) {
                log.warn {
                    "Cursor field '${sv.cursorField.first()}' not found in stream ${stream.name}, resetting stream"
                }
                streamState.reset()
                return coldStart(streamState)
            }
            /*
             * Convert cursor JsonNode to proper type (handles timestamp formatting, binary decoding, etc.).
             *
             * A missing or NULL cursor means there is no resume point: it can't serve as a lower bound,
             * because the cursor-incremental requires a non-null lower bound.
             *
             * This shouldn't be the case in v3 - an empty table checkpoint produces isNull (see
             * MsSqlServerJdbcStreamStateValue.cursorIncrementalCheckpoint), which is caught at the top of
             * create() and skips (no state is populated). It only occurs when migrating v2 state, where
             * empty tables had a cursor_based entry with a NULL cursor.
             */
            val cursorCheckpoint: JsonNode =
                if (sv.cursor == null || sv.cursor.isNull) {
                    log.warn {
                        "Cursor field '${sv.cursorField.first()}' has no stored value in stream ${stream.name}, resetting stream"
                    }
                    streamState.reset()
                    return coldStart(streamState)
                } else {
                    // Convert the stored cursor to its typed JsonNode
                    stateValueToJsonNode(cursor, sv.cursor.asText())
                }

            val upperBound = streamState.cursorUpperBound
            if (upperBound != null) {
                if (areValuesEqual(cursorCheckpoint, upperBound)) {
                    // Values are equal - incremental complete
                    return null
                }
            }

            // Views can't be sampled with TABLESAMPLE, so use non-resumable partitions
            if (isView(stream) || orderedColumns == null) {
                return MsSqlServerJdbcNonResumableCursorIncrementalPartition(
                    selectQueryGenerator,
                    streamState,
                    cursor,
                    cursorLowerBound = cursorCheckpoint,
                    isLowerBoundIncluded = false,
                    cursorCutoffTime = getCursorCutoffTime(cursor),
                )
            }
            return MsSqlServerJdbcCursorIncrementalPartition(
                selectQueryGenerator,
                streamState,
                cursor,
                cursorLowerBound = cursorCheckpoint,
                isLowerBoundIncluded = false,
                cursorUpperBound = streamState.cursorUpperBound,
                cursorCutoffTime = getCursorCutoffTime(cursor),
            )
        }
    }

    private fun unexpectedChangeTrackingState(stream: Stream): ConfigErrorException {
        val state =
            "The saved state of stream '${stream.id}' comes from a sync with Change Tracking"
        return ConfigErrorException(
            if (selectQueryGenerator.isChangeTracking) {
                "$state, but the stream is now configured to use cursor column " +
                    "'${stream.configuredCursor?.id}'. This happens when Change Tracking was " +
                    "disabled on the table and the source schema was refreshed. " +
                    REFRESH_STREAM
            } else {
                "$state, but the update method of the source is now 'Scan Changes with User " +
                    "Defined Cursor'. Clear the connection's data to reset its state, then sync " +
                    "again."
            },
        )
    }

    /** What was queried about a tracked table at the start of this READ. */
    private class TrackedTable(
        /** Where a snapshot which starts now begins, and where the change read ends. */
        val changeVersion: Long,
        val changeVersionReadAt: Long,
        /** Of the columns to sync. */
        val schema: ChangeTrackingSchema,
        /** All of them, by name. */
        val columns: Map<String, ChangeTrackingSchema.Column>,
        /** Also of all the columns. */
        val fields: List<EmittedField>,
        val primaryKey: List<String>,
        val respellableKeys: Set<String>,
        /** Splits the snapshot. */
        val orderedColumn: EmittedField,
        /** The state is no longer valid but the user wants the table to be read again. */
        val ignoreInitialState: Boolean,
    )

    private val trackedTables = ConcurrentHashMap<StreamIdentifier, TrackedTable>()

    /**
     * The CDK calls this until it returns null, that is until the changes are read up to the
     * version which was current on the first call. Reading a newer one would never end on a busy
     * database.
     *
     * Only the first call may fail. A later one follows a checkpoint, which may be lost in socket
     * mode when an exception comes from here, so anything that can go wrong by then is checked by
     * [MsSqlServerJdbcStreamState.validatePartition].
     */
    private fun createForTrackedTable(
        streamState: MsSqlServerJdbcStreamState,
    ): MsSqlServerJdbcPartition? {
        val stream: Stream = streamState.stream
        var state: MsSqlServerChangeTrackingStateValue? =
            MsSqlServerChangeTrackingStateValue.parse(
                stream.id,
                streamState.streamFeedBootstrap.currentState,
            )
        var table: TrackedTable? = trackedTables[stream.id]
        if (table == null) {
            validateMetaColumns(stream)
            table = queryTrackedTable(stream, state)
            trackedTables[stream.id] = table
            if (table.ignoreInitialState) state = null
            streamState.versionReadAt = table.changeVersionReadAt
        }
        // Needed as soon as the CDK prepares to emit records, even when there are none.
        selectQueryGenerator.snapshotVersions[stream.id] =
            if (state?.pkName != null) state.changeVersion else table.changeVersion
        // Only before the first checkpoint of this READ, because all of them have the new schema.
        val isRefreshNeeded: Boolean =
            state != null && table.schema.changesSince(state.schema).needRefresh.isNotEmpty()
        // The state before a snapshot. The schema in a checkpoint is the one which all the rows
        // sent up to there have, and here there are none.
        fun startAt(changeVersion: Long) =
            MsSqlServerChangeTrackingStateValue(
                changeVersion = changeVersion,
                pkName = table.orderedColumn.id,
                schema = table.schema,
            )
        if (state == null) {
            return MsSqlServerJdbcChangeTrackingSnapshotStartPartition(
                selectQueryGenerator,
                streamState,
                startAt(table.changeVersion),
            )
        }
        val changeVersion: Long = state.changeVersion
        if (isRefreshNeeded && (state.pkName != null || changeVersion == table.changeVersion)) {
            // An unfinished snapshot starts again, but from the same version: the changes since
            // then include deletes of rows which were already sent.
            return MsSqlServerJdbcChangeTrackingSnapshotStartPartition(
                selectQueryGenerator,
                streamState,
                startAt(changeVersion),
            )
        }
        if (state.pkName != null) {
            // Also from the same version when it can't be resumed.
            val resumeColumn: EmittedField? = findResumeColumn(state, table)
            val pkValue: JsonNode? = state.pkValue?.takeIf { resumeColumn != null }
            val splitColumn: EmittedField = resumeColumn ?: table.orderedColumn
            log.info {
                "Reading the whole table ${stream.id.quoted()} at change version $changeVersion" +
                    if (pkValue == null) "." else ", resuming after $pkValue."
            }
            return MsSqlServerJdbcChangeTrackingSnapshotPartition(
                selectQueryGenerator,
                streamState,
                listOf(splitColumn),
                lowerBound = pkValue?.let { listOf(extractPkLowerBound(it, splitColumn)) },
                upperBound = null,
                state.copy(pkName = null, pkValue = null, schema = table.schema),
            )
        }
        if (changeVersion == table.changeVersion) return null
        return MsSqlServerJdbcChangeTrackingPartition(
            selectQueryGenerator,
            streamState,
            table.primaryKey,
            table.respellableKeys,
            state,
            // The changes come first because a snapshot doesn't have the deletes.
            if (isRefreshNeeded) startAt(table.changeVersion)
            else state.copy(changeVersion = table.changeVersion, schema = table.schema),
        )
    }

    /**
     * Unlike with CDC, a delete has no values but the key, and would empty the other columns if it
     * were taken for an update.
     */
    private fun validateMetaColumns(stream: Stream) {
        val missing: List<String> =
            listOf(
                    MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.id to
                        "The destination needs it to keep the latest version of each row.",
                    CommonMetaField.CDC_DELETED_AT.id to
                        "Without it, deletes can't be told apart from updates.",
                )
                .filter { (column, _) -> stream.configuredMetaFields.none { it.id == column } }
                .map { (column, reason) ->
                    "Column '$column' of table ${stream.id.quoted()} is not selected. $reason"
                }
        if (missing.isEmpty()) return
        throw ConfigErrorException(
            missing.joinToString(" ") +
                " Select ${if (missing.size == 1) "it" else "them"} again in the schema of the " +
                "connection.",
        )
    }

    /**
     * The column to resume an unfinished snapshot with, or null when the table must be read from
     * its beginning because the column is gone or another one, or its values may be ordered
     * differently.
     */
    private fun findResumeColumn(
        state: MsSqlServerChangeTrackingStateValue,
        table: TrackedTable,
    ): EmittedField? {
        val column: ChangeTrackingSchema.Column = table.columns[state.pkName] ?: return null
        val saved: ChangeTrackingSchema.Column? =
            state.schema.columns.find { it.name == state.pkName }
        // SQL Server doesn't let the type of a primary key column of a tracked table change.
        val isSame: Boolean =
            if (saved == null) column.name in table.primaryKey else saved == column
        return table.fields.find { it.id == column.name && isSame }
    }

    private fun queryTrackedTable(
        stream: Stream,
        state: MsSqlServerChangeTrackingStateValue?,
    ): TrackedTable =
        JdbcConnectionFactory(config).get().use { connection ->
            val live: MsSqlServerLiveChangeData = queryLiveChangeData(connection, stream.id)
            log.info {
                "Change Tracking of table ${live.tableName}: saved version " +
                    "${state?.changeVersion ?: "none"}, current version ${live.currentVersion}, " +
                    "minimum valid version ${live.minValidVersion}, retention " +
                    "${live.database.retentionSetting}."
            }
            val problem: String? = state?.let {
                live.findInvalid(it, isSnapshot = it.pkName != null)
            }
            if (problem != null) {
                val configuration =
                    config.incrementalReplicationConfiguration
                        as ChangeTrackingIncrementalConfiguration
                if (
                    configuration.invalidChangeVersionBehavior ==
                        InvalidChangeVersionBehavior.FAIL_SYNC
                ) {
                    throw live.invalidVersionError(problem)
                }
                log.warn { "$problem Reading the whole table again." }
            }
            val columns: Map<String, Pair<ChangeTrackingSchema.Column, Boolean>> =
                queryColumns(connection, live.table.objectId)
            val syncedColumns: Set<String> = stream.fields.map { it.id }.toSet()
            val missing: Set<String> = syncedColumns - columns.keys
            if (missing.isNotEmpty()) {
                throw ConfigErrorException(
                    "Table ${live.tableName} does not have ${missing.columnNames()} any more. " +
                        "Refresh the source schema, then sync again.",
                )
            }
            val notSynced: Set<String> = columns.keys - syncedColumns
            if (notSynced.isNotEmpty()) {
                log.info {
                    "Table ${live.tableName} has ${notSynced.columnNames()}, which is not synced."
                }
            }
            val schema =
                ChangeTrackingSchema(
                    live.table.objectId,
                    live.table.sideTableId,
                    live.table.beginVersion,
                    syncedColumns.map { columns.getValue(it).first }.sortedBy { it.id },
                )
            if (state != null && problem == null) {
                val changes: ChangeTrackingSchema.Changes = schema.changesSince(state.schema)
                if (changes.others.isNotEmpty()) {
                    log.info { "Table ${live.tableName}: ${changes.others.joinToString()}." }
                }
                if (changes.needRefresh.isNotEmpty()) {
                    log.warn {
                        "Reading the whole table ${live.tableName} again, because " +
                            "${changes.needRefresh.joinToString()}."
                    }
                }
            }
            // This may be a column of a clustered index which isn't the primary key. When it is
            // nullable, the bounds of the partitions would leave out the row where it is null. When
            // it isn't synced, the state wouldn't tell whether it was changed.
            val orderedColumn: String? =
                metadataQuerier.getOrderedColumnForSync(stream.id)?.takeIf { name ->
                    name in syncedColumns && !columns.getValue(name).second
                }
            val fields: List<EmittedField> =
                (stream.fields + metadataQuerier.fields(stream.id)).distinctBy { it.id }
            TrackedTable(
                live.currentVersion,
                live.currentVersionReadAt,
                schema,
                columns.mapValues { it.value.first },
                fields,
                live.table.primaryKey,
                live.table.respellableKeys,
                (orderedColumn ?: live.table.primaryKey.first()).let { name ->
                    fields.first { it.id == name }
                },
                ignoreInitialState = problem != null,
            )
        }

    private fun Set<String>.columnNames(): String =
        joinToString(prefix = if (size == 1) "column " else "columns ") { "'$it'" }

    private fun handleFullRefreshWithoutPk(
        streamState: MsSqlServerJdbcStreamState,
    ): MsSqlServerJdbcPartition? {
        if (
            streamState.streamFeedBootstrap.currentState ==
                MsSqlServerJdbcStreamStateValue.snapshotCompleted
        ) {
            return null
        }
        log.info {
            "Stream ${streamState.stream.name} is a view or has no ordered column. " +
                "Using non-resumable snapshot."
        }
        return MsSqlServerJdbcNonResumableSnapshotPartition(
            selectQueryGenerator,
            streamState,
        )
    }

    private fun extractPkLowerBound(
        pkValue: JsonNode?,
        orderedColumnForSync: EmittedField,
    ): JsonNode {
        return when {
            pkValue == null || pkValue.isNull -> Jsons.nullNode()
            pkValue.isTextual -> stateValueToJsonNode(orderedColumnForSync, pkValue.asText())
            else -> pkValue
        }
    }

    private fun getCursorCutoffTime(cursorField: EmittedField): JsonNode? {
        val incrementalConfig = config.incrementalReplicationConfiguration
        return if (
            incrementalConfig is UserDefinedCursorIncrementalConfiguration &&
                incrementalConfig.excludeTodaysData &&
                MsSqlServerCursorCutoffTimeProvider.isTemporalType(
                    cursorField,
                )
        ) {
            val cutoffTime = MsSqlServerCursorCutoffTimeProvider.getCutoffTime(cursorField)
            log.info { "Using cursor cutoff time: $cutoffTime for field '${cursorField.id}'" }
            cutoffTime
        } else {
            null
        }
    }

    /**
     * Compares two JsonNode values for equality, with special handling for numeric types. This is
     * needed because NUMERIC columns may have values like "11" stored in state but retrieved as
     * "11.0" from database, and they should be considered equal.
     */
    private fun areValuesEqual(a: JsonNode, b: JsonNode): Boolean {
        // Handle numeric comparisons - compare as BigDecimal to handle 13.0 == 13
        if (a.isNumber && b.isNumber) {
            return try {
                a.decimalValue().compareTo(b.decimalValue()) == 0
            } catch (e: Exception) {
                log.warn(e) {
                    "Failed to compare numeric values, falling back to string comparison"
                }
                a.toString() == b.toString()
            }
        }
        // For non-numeric values, use standard equality
        return a == b
    }

    override fun split(
        unsplitPartition: MsSqlServerJdbcPartition,
        opaqueStateValues: List<OpaqueStateValue>,
    ): List<MsSqlServerJdbcPartition> {
        return when (unsplitPartition) {
            is MsSqlServerJdbcRfrSnapshotPartition -> unsplitPartition.split(opaqueStateValues)
            is MsSqlServerJdbcCdcRfrSnapshotPartition -> unsplitPartition.split(opaqueStateValues)
            is MsSqlServerJdbcCdcSnapshotPartition -> unsplitPartition.split(opaqueStateValues)
            is MsSqlServerJdbcSnapshotWithCursorPartition ->
                unsplitPartition.split(opaqueStateValues)
            is MsSqlServerJdbcSplittableSnapshotWithCursorPartition -> listOf(unsplitPartition)
            is MsSqlServerJdbcCursorIncrementalPartition -> listOf(unsplitPartition)
            is MsSqlServerJdbcNonResumableSnapshotPartition -> listOf(unsplitPartition)
            is MsSqlServerJdbcNonResumableSnapshotWithCursorPartition -> listOf(unsplitPartition)
            is MsSqlServerJdbcNonResumableCursorIncrementalPartition -> listOf(unsplitPartition)
            is MsSqlServerJdbcChangeTrackingSnapshotPartition ->
                unsplitPartition.split(opaqueStateValues)
            is MsSqlServerJdbcChangeTrackingSnapshotStartPartition,
            is MsSqlServerJdbcChangeTrackingPartition -> listOf(unsplitPartition)
        }
    }

    companion object {
        const val DATETIME_PATTERN = "yyyy-MM-dd'T'HH:mm:ss.SSSSSS"
        val outputDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern(DATETIME_PATTERN)

        val TIMESTAMP_WITHOUT_FRACT_SECOND_PATTERN = "yyyy-MM-dd'T'HH:mm:ss"
        val inputDateFormatter: DateTimeFormatter =
            DateTimeFormatterBuilder()
                .appendPattern(TIMESTAMP_WITHOUT_FRACT_SECOND_PATTERN)
                .optionalStart()
                .appendFraction(ChronoField.NANO_OF_SECOND, 1, 6, true)
                .optionalEnd()
                .toFormatter()

        // Parser for timestamps without timezone info
        val timestampWithoutTimezoneParser: DateTimeFormatter =
            DateTimeFormatterBuilder()
                .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
                .optionalStart()
                .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
                .optionalEnd()
                .toFormatter()

        // Parser for timestamps with timezone info
        val timestampWithTimezoneParser: DateTimeFormatter =
            DateTimeFormatterBuilder()
                .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
                .optionalStart()
                .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
                .optionalEnd()
                .appendOffset("+HH:MM", "Z")
                .toFormatter()
    }
}
