/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.read

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.output.sockets.toJson
import io.airbyte.cdk.util.Jsons

/** Builds a WHERE clause from lower/upper bounds on checkpoint columns. */
fun buildWhereClause(
    checkpointColumns: List<EmittedField>,
    lowerBound: List<JsonNode>?,
    upperBound: List<JsonNode>?,
    isLowerBoundIncluded: Boolean,
): WhereNode {
    val zippedLowerBound: List<Pair<EmittedField, JsonNode>> =
        lowerBound?.let { checkpointColumns.zip(it) } ?: listOf()
    val lowerBoundDisj: List<WhereClauseNode> =
        zippedLowerBound.mapIndexed { idx: Int, (gtCol: EmittedField, gtValue: JsonNode) ->
            // The inclusive comparison applies to the last column of the *bound*, which may be a
            // strict prefix of the checkpoint columns (split partitions only bound the first
            // primary key column). Comparing against checkpointColumns.size would make the lower
            // bound exclusive for every composite-key table and skip all rows sharing the minimum.
            val lastLeaf: WhereClauseLeafNode =
                if (isLowerBoundIncluded && idx == zippedLowerBound.size - 1) {
                    GreaterOrEqual(gtCol, gtValue)
                } else {
                    Greater(gtCol, gtValue)
                }
            And(
                zippedLowerBound.take(idx).map { (eqCol: EmittedField, eqValue: JsonNode) ->
                    Equal(eqCol, eqValue)
                } + listOf(lastLeaf),
            )
        }
    val zippedUpperBound: List<Pair<EmittedField, JsonNode>> =
        upperBound?.let { checkpointColumns.zip(it) } ?: listOf()
    val upperBoundDisj: List<WhereClauseNode> =
        zippedUpperBound.mapIndexed { idx: Int, (leqCol: EmittedField, leqValue: JsonNode) ->
            val lastLeaf: WhereClauseLeafNode =
                if (idx < zippedUpperBound.size - 1) {
                    Lesser(leqCol, leqValue)
                } else {
                    LesserOrEqual(leqCol, leqValue)
                }
            And(
                zippedUpperBound.take(idx).map { (eqCol: EmittedField, eqValue: JsonNode) ->
                    Equal(eqCol, eqValue)
                } + listOf(lastLeaf),
            )
        }
    // Don't create WHERE clauses when there are no bounds
    if (lowerBoundDisj.isEmpty() && upperBoundDisj.isEmpty()) {
        return NoWhere
    }

    // Build WHERE clause components only for non-empty bounds
    val clauses = mutableListOf<WhereClauseNode>()
    if (lowerBoundDisj.isNotEmpty()) {
        clauses.add(Or(lowerBoundDisj))
    }
    if (upperBoundDisj.isNotEmpty()) {
        clauses.add(Or(upperBoundDisj))
    }

    return when (clauses.size) {
        1 -> Where(clauses.first())
        else -> Where(And(clauses))
    }
}

/** Base class for default implementations of [JdbcPartition]. */
sealed class DefaultJdbcPartition(
    val selectQueryGenerator: SelectQueryGenerator,
    final override val streamState: DefaultJdbcStreamState,
) : JdbcPartition<DefaultJdbcStreamState> {
    val stream: Stream = streamState.stream
    val from = From(stream.name, stream.namespace)
}

/** Base class for default implementations of [JdbcPartition] for unsplittable partitions. */
sealed class DefaultJdbcUnsplittablePartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
) : DefaultJdbcPartition(selectQueryGenerator, streamState) {

    override val nonResumableQuery: SelectQuery
        get() = selectQueryGenerator.generate(nonResumableQuerySpec.optimize())

    open val nonResumableQuerySpec = SelectQuerySpec(SelectColumns(stream.fields), from)

    override fun samplingQuery(sampleRateInvPow2: Int): SelectQuery {
        val sampleSize: Int = streamState.sharedState.maxSampleSize
        val querySpec =
            SelectQuerySpec(
                SelectColumns(stream.fields),
                FromSample(stream.name, stream.namespace, sampleRateInvPow2, sampleSize),
            )
        return selectQueryGenerator.generate(querySpec.optimize())
    }
}

/** Default implementation of a [JdbcPartition] for an unsplittable snapshot partition. */
class DefaultJdbcUnsplittableSnapshotPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
) : DefaultJdbcUnsplittablePartition(selectQueryGenerator, streamState) {

    override val completeState: OpaqueStateValue = DefaultJdbcStreamStateValue.snapshotCompleted
}

/**
 * Default implementation of a [JdbcPartition] for an unsplittable snapshot partition preceding a
 * cursor-based incremental sync.
 */
class DefaultJdbcUnsplittableSnapshotWithCursorPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    val cursor: EmittedField,
) :
    DefaultJdbcUnsplittablePartition(selectQueryGenerator, streamState),
    JdbcCursorPartition<DefaultJdbcStreamState> {

    override val completeState: OpaqueStateValue
        get() =
            DefaultJdbcStreamStateValue.cursorIncrementalCheckpoint(
                cursor,
                cursorCheckpoint = streamState.cursorUpperBound!!,
            )

    override val cursorUpperBoundQuery: SelectQuery
        get() = selectQueryGenerator.generate(cursorUpperBoundQuerySpec.optimize())

    val cursorUpperBoundQuerySpec = SelectQuerySpec(SelectColumnMaxValue(cursor), from)
}

/** Base class for default implementations of [JdbcPartition] for splittable partitions. */
sealed class DefaultJdbcSplittablePartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    val checkpointColumns: List<EmittedField>,
) :
    DefaultJdbcPartition(selectQueryGenerator, streamState),
    JdbcSplittablePartition<DefaultJdbcStreamState> {
    abstract val lowerBound: List<JsonNode>?
    abstract val upperBound: List<JsonNode>?

    override val nonResumableQuery: SelectQuery
        get() = selectQueryGenerator.generate(nonResumableQuerySpec.optimize())

    val nonResumableQuerySpec: SelectQuerySpec
        get() = SelectQuerySpec(SelectColumns(stream.fields), from, where)

    override fun resumableQuery(limit: Long): SelectQuery {
        val querySpec =
            SelectQuerySpec(
                SelectColumns((stream.fields + checkpointColumns).distinct()),
                from,
                where,
                OrderBy(checkpointColumns),
                Limit(limit),
            )
        return selectQueryGenerator.generate(querySpec.optimize())
    }

    override fun samplingQuery(sampleRateInvPow2: Int): SelectQuery {
        val sampleSize: Int = streamState.sharedState.maxSampleSize
        val querySpec =
            SelectQuerySpec(
                SelectColumns(stream.fields + checkpointColumns),
                FromSample(stream.name, stream.namespace, sampleRateInvPow2, sampleSize, where),
                NoWhere, // WHERE is already in FromSample, don't duplicate in outer query
                OrderBy(checkpointColumns),
            )
        return selectQueryGenerator.generate(querySpec.optimize())
    }

    val where: WhereNode
        get() = buildWhereClause(checkpointColumns, lowerBound, upperBound, isLowerBoundIncluded)

    open val isLowerBoundIncluded: Boolean = false
}

/** Default implementation of a [JdbcPartition] for a splittable snapshot partition. */
class DefaultJdbcSplittableSnapshotPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    primaryKey: List<EmittedField>,
    override val lowerBound: List<JsonNode>?,
    override val upperBound: List<JsonNode>?,
) : DefaultJdbcSplittablePartition(selectQueryGenerator, streamState, primaryKey) {

    override val completeState: OpaqueStateValue
        get() =
            when (upperBound) {
                null -> DefaultJdbcStreamStateValue.snapshotCompleted
                else ->
                    DefaultJdbcStreamStateValue.snapshotCheckpoint(
                        primaryKey = checkpointColumns,
                        primaryKeyCheckpoint = upperBound,
                    )
            }

    override fun incompleteState(lastRecord: SelectQuerier.ResultRow): OpaqueStateValue =
        DefaultJdbcStreamStateValue.snapshotCheckpoint(
            primaryKey = checkpointColumns,
            primaryKeyCheckpoint =
                checkpointColumns.map { lastRecord.data.toJson()[it.id] ?: Jsons.nullNode() },
        )
}

/**
 * Default implementation of a [JdbcPartition] for a splittable partition involving cursor columns.
 */
sealed class DefaultJdbcCursorPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    checkpointColumns: List<EmittedField>,
    val cursor: EmittedField,
    private val explicitCursorUpperBound: JsonNode?,
) :
    DefaultJdbcSplittablePartition(selectQueryGenerator, streamState, checkpointColumns),
    JdbcCursorPartition<DefaultJdbcStreamState> {

    val cursorUpperBound: JsonNode
        get() = explicitCursorUpperBound ?: streamState.cursorUpperBound ?: Jsons.nullNode()

    override val cursorUpperBoundQuery: SelectQuery
        get() = selectQueryGenerator.generate(cursorUpperBoundQuerySpec.optimize())

    val cursorUpperBoundQuerySpec = SelectQuerySpec(SelectColumnMaxValue(cursor), from)
}

/**
 * Default implementation of a [JdbcPartition] for a splittable snapshot partition preceding a
 * cursor-based incremental sync.
 */
class DefaultJdbcSplittableSnapshotWithCursorPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    primaryKey: List<EmittedField>,
    override val lowerBound: List<JsonNode>?,
    override val upperBound: List<JsonNode>?,
    cursor: EmittedField,
    cursorUpperBound: JsonNode?,
) :
    DefaultJdbcCursorPartition(
        selectQueryGenerator,
        streamState,
        primaryKey,
        cursor,
        cursorUpperBound,
    ) {

    override val completeState: OpaqueStateValue
        get() =
            when (upperBound) {
                null ->
                    DefaultJdbcStreamStateValue.cursorIncrementalCheckpoint(
                        cursor,
                        cursorUpperBound,
                    )
                else ->
                    DefaultJdbcStreamStateValue.snapshotWithCursorCheckpoint(
                        primaryKey = checkpointColumns,
                        primaryKeyCheckpoint = upperBound,
                        cursor,
                        cursorUpperBound,
                    )
            }

    override fun incompleteState(lastRecord: SelectQuerier.ResultRow): OpaqueStateValue =
        DefaultJdbcStreamStateValue.snapshotWithCursorCheckpoint(
            primaryKey = checkpointColumns,
            primaryKeyCheckpoint =
                checkpointColumns.map { lastRecord.data.toJson()[it.id] ?: Jsons.nullNode() },
            cursor,
            cursorUpperBound,
        )
}

class DefaultUnsplittableJdbcCursorIncrementalPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    val cursor: EmittedField,
    val cursorLowerBound: JsonNode,
    val isLowerBoundIncluded: Boolean,
    val explicitCursorUpperBound: JsonNode?,
) :
    JdbcCursorPartition<DefaultJdbcStreamState>,
    DefaultJdbcUnsplittablePartition(selectQueryGenerator, streamState) {

    val cursorUpperBound: JsonNode
        get() = explicitCursorUpperBound ?: streamState.cursorUpperBound ?: Jsons.nullNode()

    override val cursorUpperBoundQuery: SelectQuery
        get() = selectQueryGenerator.generate(cursorUpperBoundQuerySpec.optimize())

    val cursorUpperBoundQuerySpec = SelectQuerySpec(SelectColumnMaxValue(cursor), from)

    val lowerBound: List<JsonNode> = listOf(cursorLowerBound)
    val upperBound: List<JsonNode>
        get() = listOf(cursorUpperBound)

    override val completeState: OpaqueStateValue
        get() =
            DefaultJdbcStreamStateValue.cursorIncrementalCheckpoint(
                cursor,
                cursorCheckpoint = cursorUpperBound,
            )

    override val nonResumableQuerySpec: SelectQuerySpec
        get() = SelectQuerySpec(SelectColumns(stream.fields), from, where)

    val checkpointColumns: List<EmittedField> = listOf(cursor)
    val where: WhereNode
        get() = buildWhereClause(checkpointColumns, lowerBound, upperBound, isLowerBoundIncluded)

    override fun samplingQuery(sampleRateInvPow2: Int): SelectQuery {
        val sampleSize: Int = streamState.sharedState.maxSampleSize
        val querySpec =
            SelectQuerySpec(
                SelectColumns(stream.fields + checkpointColumns),
                FromSample(stream.name, stream.namespace, sampleRateInvPow2, sampleSize, where),
                NoWhere, // WHERE is already in FromSample, don't duplicate in outer query
                OrderBy(checkpointColumns),
            )
        return selectQueryGenerator.generate(querySpec.optimize())
    }
}

/**
 * Default implementation of a [JdbcPartition] for a cursor incremental partition. These are always
 * splittable.
 */
class DefaultJdbcCursorIncrementalPartition(
    selectQueryGenerator: SelectQueryGenerator,
    streamState: DefaultJdbcStreamState,
    cursor: EmittedField,
    val cursorLowerBound: JsonNode,
    override val isLowerBoundIncluded: Boolean,
    cursorUpperBound: JsonNode?,
) :
    DefaultJdbcCursorPartition(
        selectQueryGenerator,
        streamState,
        listOf(cursor),
        cursor,
        cursorUpperBound,
    ) {

    override val lowerBound: List<JsonNode> = listOf(cursorLowerBound)
    override val upperBound: List<JsonNode>
        get() = listOf(cursorUpperBound)

    override val completeState: OpaqueStateValue
        get() =
            DefaultJdbcStreamStateValue.cursorIncrementalCheckpoint(
                cursor,
                cursorCheckpoint = cursorUpperBound,
            )

    override fun incompleteState(lastRecord: SelectQuerier.ResultRow): OpaqueStateValue =
        DefaultJdbcStreamStateValue.cursorIncrementalCheckpoint(
            cursor,
            cursorCheckpoint = lastRecord.data.toJson()[cursor.id] ?: Jsons.nullNode(),
        )
}
