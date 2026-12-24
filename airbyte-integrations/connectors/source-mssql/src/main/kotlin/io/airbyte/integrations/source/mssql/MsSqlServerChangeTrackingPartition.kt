/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.data.CdcOffsetDateTimeCodec
import io.airbyte.cdk.data.LeafAirbyteSchemaType
import io.airbyte.cdk.data.LongCodec
import io.airbyte.cdk.discover.CommonMetaField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.jdbc.AnyAccessor
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.JdbcGetter
import io.airbyte.cdk.jdbc.LongFieldType
import io.airbyte.cdk.jdbc.LosslessJdbcFieldType
import io.airbyte.cdk.jdbc.ObjectGetter
import io.airbyte.cdk.output.sockets.toJson
import io.airbyte.cdk.read.DefaultJdbcSharedState
import io.airbyte.cdk.read.DefaultJdbcStreamState
import io.airbyte.cdk.read.JdbcConcurrentPartitionsCreator
import io.airbyte.cdk.read.JdbcNonResumablePartitionReader
import io.airbyte.cdk.read.JdbcPartition
import io.airbyte.cdk.read.JdbcPartitionFactory
import io.airbyte.cdk.read.JdbcPartitionsCreator
import io.airbyte.cdk.read.JdbcPartitionsCreatorFactory
import io.airbyte.cdk.read.JdbcSequentialPartitionsCreator
import io.airbyte.cdk.read.JdbcSharedState
import io.airbyte.cdk.read.JdbcStreamState
import io.airbyte.cdk.read.MODE_PROPERTY
import io.airbyte.cdk.read.PartitionReader
import io.airbyte.cdk.read.PartitionsCreatorFactory
import io.airbyte.cdk.read.SelectQuerier
import io.airbyte.cdk.read.SelectQuery
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong

private val log = KotlinLogging.logger {}

/** Any partition of a stream which is synced with Change Tracking. */
sealed interface MsSqlServerChangeTrackingPartition {
    /** The state which this partition starts from. */
    val initialState: MsSqlServerChangeTrackingStateValue
}

/**
 * Comes before the snapshot of a tracked table. It has no rows, only a checkpoint which saves the
 * change version from before the snapshot. If the first attempt at the snapshot fails without any
 * other checkpoint, the next one must start from the same version: from a newer one it would miss
 * the deletes of rows which were already sent.
 */
class MsSqlServerJdbcChangeTrackingSnapshotStartPartition(
    selectQueryGenerator: MsSqlSourceOperations,
    streamState: MsSqlServerJdbcStreamState,
    override val initialState: MsSqlServerChangeTrackingStateValue,
) :
    MsSqlServerJdbcPartition(selectQueryGenerator, streamState),
    MsSqlServerChangeTrackingPartition {
    override val completeState: OpaqueStateValue = initialState.toOpaqueStateValue()

    override val nonResumableQuery: SelectQuery
        get() = error("There is nothing to read.")
}

/**
 * Snapshot of a tracked table, or part of one. Every checkpoint carries the change version from
 * before the snapshot, so that the changes made while it runs are read after it.
 */
class MsSqlServerJdbcChangeTrackingSnapshotPartition(
    selectQueryGenerator: MsSqlSourceOperations,
    streamState: MsSqlServerJdbcStreamState,
    primaryKey: List<EmittedField>,
    override val lowerBound: List<JsonNode>?,
    override val upperBound: List<JsonNode>?,
    override val initialState: MsSqlServerChangeTrackingStateValue,
) :
    MsSqlServerJdbcResumablePartition(selectQueryGenerator, streamState, primaryKey),
    MsSqlServerChangeTrackingPartition {
    private val operations: MsSqlSourceOperations = selectQueryGenerator

    override fun tryAcquireResourcesForCreator(): JdbcPartitionsCreator.AcquiredResources? =
        if (streamState.isVersionVisible()) super.tryAcquireResourcesForCreator() else null

    override val completeState: OpaqueStateValue
        get() = checkpoint(upperBound?.first())

    override fun incompleteState(lastRecord: SelectQuerier.ResultRow): OpaqueStateValue =
        checkpoint(lastRecord.data.toJson()[checkpointColumns.first().id])

    private fun checkpoint(primaryKeyValue: JsonNode?): OpaqueStateValue =
        initialState
            .copy(
                pkName = primaryKeyValue?.let { checkpointColumns.first().id },
                pkValue = primaryKeyValue,
            )
            .toOpaqueStateValue()

    fun split(
        opaqueStateValues: List<OpaqueStateValue>,
    ): List<MsSqlServerJdbcChangeTrackingSnapshotPartition> {
        val inners: List<List<JsonNode>> = opaqueStateValues.map { listOf(it["pk_val"]) }
        val lbs: List<List<JsonNode>?> = listOf(lowerBound) + inners
        val ubs: List<List<JsonNode>?> = inners + listOf(upperBound)
        return lbs.zip(ubs).map { (lowerBound, upperBound) ->
            MsSqlServerJdbcChangeTrackingSnapshotPartition(
                operations,
                streamState,
                checkpointColumns,
                lowerBound,
                upperBound,
                initialState,
            )
        }
    }
}

/**
 * All the changes after the version in [initialState], in one query. The next read starts from the
 * version in the final state. A snapshot follows when that state is one from before a snapshot.
 *
 * This is neither splittable nor a cursor partition: the changes don't come in any order, so there
 * is nothing to resume from in the middle.
 */
class MsSqlServerJdbcChangeTrackingPartition(
    private val operations: MsSqlSourceOperations,
    streamState: MsSqlServerJdbcStreamState,
    private val primaryKey: List<String>,
    /** See [ChangeTrackedTable.respellableKeys]. */
    private val respellableKeys: Set<String>,
    override val initialState: MsSqlServerChangeTrackingStateValue,
    finalState: MsSqlServerChangeTrackingStateValue,
) : MsSqlServerJdbcPartition(operations, streamState), MsSqlServerChangeTrackingPartition {
    val changeVersion: Long = finalState.changeVersion
    private val startedAt: Instant = Instant.now()
    private val numUpserts = AtomicLong()
    private val numDeletes = AtomicLong()

    override fun tryAcquireResourcesForCreator(): JdbcPartitionsCreator.AcquiredResources? =
        if (streamState.isVersionVisible()) super.tryAcquireResourcesForCreator() else null

    override val completeState: OpaqueStateValue = finalState.toOpaqueStateValue()

    /**
     * Whether a row is an upsert or a delete depends on the table and not on SYS_CHANGE_OPERATION,
     * because the two may be read at different times.
     *
     * Changes after [changeVersion] are read too, and again by the next read. If they were left to
     * it, a row which changes all the time would never be read. Their cursor is [changeVersion], so
     * that no record is above the version which is saved.
     *
     * Without RECOMPILE the server may reuse a plan made when there were few changes, which doesn't
     * finish when there are many. FORCESEEK keeps it from scanning the table to read a few changes;
     * it can always be satisfied because a tracked table has a primary key.
     */
    override val nonResumableQuery: SelectQuery by lazy {
        val table: String = stream.id.quoted()
        val joinCondition: String =
            primaryKey.joinToString(" AND ") { "t.${it.quoted()} = ct.${it.quoted()}" }
        val isDeleted = "t.${primaryKey.first().quoted()} IS NULL"
        val cursor = "CASE WHEN ct.SYS_CHANGE_VERSION > ? THEN ? ELSE ct.SYS_CHANGE_VERSION END"
        val syncTime: OffsetDateTime =
            streamState.streamFeedBootstrap.outputConsumer.recordEmittedAt.atOffset(ZoneOffset.UTC)
        val syncTimeBinding =
            SelectQuery.Binding(CdcOffsetDateTimeCodec.encode(syncTime), CdcTimestampFieldType())
        val fromBinding =
            SelectQuery.Binding(LongCodec.encode(initialState.changeVersion), LongFieldType)
        val toBinding = SelectQuery.Binding(LongCodec.encode(changeVersion), LongFieldType)
        val sql: String
        if (respellableKeys.isEmpty()) {
            val columns: List<String> =
                stream.fields.map {
                    with(operations) { (if (it.id in primaryKey) "ct." else "t.") + it.sql() }
                }
            sql =
                "SELECT ${columns.joinToString()}, $cursor, ?, " +
                    "CASE WHEN $isDeleted THEN ? END " +
                    "FROM CHANGETABLE(CHANGES $table, ?) AS ct " +
                    "LEFT JOIN $table AS t WITH (FORCESEEK) ON $joinCondition " +
                    "OPTION (RECOMPILE)"
        } else {
            // The key of a change is spelled as before the first change after the initial version,
            // which is how the destination has it. When the row now has another spelling, two
            // records are needed: a delete of the old one and an upsert of the new one. A spelling
            // which was read from a change after [changeVersion] stays in the destination if the
            // key is respelled or deleted before the next read. Keys are rarely updated.
            //
            // The version of these deletes is not the one of the change but lower, though not below
            // the initial one: a destination may consider both spellings equal, and then the upsert
            // must win.
            val columns: List<String> =
                stream.fields.map {
                    val column: String = with(operations) { it.sql() }
                    when (it.id) {
                        in respellableKeys ->
                            "COALESCE(CASE WHEN r.is_old = 0 THEN t.$column END, ct.$column)"
                        in primaryKey -> "ct.$column"
                        else -> "CASE WHEN r.is_old = 0 THEN t.$column END"
                    }
                }
            val isRespelled: String =
                respellableKeys.joinToString(" OR ") { name: String ->
                    // Zeros at the end make no difference to the first one.
                    listOf("CAST(%s AS VARBINARY(8000))", "DATALENGTH(%s)").joinToString(" OR ") {
                        "${it.replace("%s", "t.${name.quoted()}")} <> " +
                            it.replace("%s", "ct.${name.quoted()}")
                    }
                }
            sql =
                "SELECT ${columns.joinToString()}, " +
                    "$cursor - r.is_old, ?, CASE WHEN r.is_old = 1 OR $isDeleted THEN ? END " +
                    "FROM CHANGETABLE(CHANGES $table, ?) AS ct " +
                    "LEFT JOIN $table AS t WITH (FORCESEEK) ON $joinCondition " +
                    "CROSS JOIN (VALUES (0), (1)) AS r (is_old) " +
                    "WHERE r.is_old = 0 OR $isRespelled " +
                    "OPTION (RECOMPILE)"
        }
        val bindings: List<SelectQuery.Binding> =
            listOf(toBinding, toBinding, syncTimeBinding, syncTimeBinding, fromBinding)
        SelectQuery(
            sql,
            stream.fields +
                EmittedField(
                    MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.id,
                    LongFieldType,
                ) +
                EmittedField(CommonMetaField.CDC_UPDATED_AT.id, CdcTimestampFieldType()) +
                EmittedField(
                    CommonMetaField.CDC_DELETED_AT.id,
                    CdcTimestampFieldType { rs, colIdx ->
                        CDC_TIMESTAMP_GETTER.get(rs, colIdx).also {
                            (if (it == null) numUpserts else numDeletes).incrementAndGet()
                        }
                    },
                ),
            bindings,
        )
    }

    fun logSummary() {
        log.info {
            "Read ${numUpserts.get()} upsert(s) and ${numDeletes.get()} delete(s) from the changes " +
                "of table ${stream.id.quoted()} after version ${initialState.changeVersion}, saving " +
                "version $changeVersion, in " +
                "${Duration.between(startedAt, Instant.now()).toMillis()} ms."
        }
    }
}

/** Far more than needed, and a sync which reads something hardly notices. */
private val VERSION_VISIBILITY_MARGIN: Duration = Duration.ofMillis(100)

private val CDC_TIMESTAMP_GETTER = ObjectGetter(OffsetDateTime::class.java)

/** For the values of [CommonMetaField.CDC_UPDATED_AT] which come from a query. */
class CdcTimestampFieldType(
    getter: JdbcGetter<OffsetDateTime> = CDC_TIMESTAMP_GETTER,
) :
    LosslessJdbcFieldType<OffsetDateTime, OffsetDateTime>(
        LeafAirbyteSchemaType.STRING,
        getter,
        CdcOffsetDateTimeCodec,
        CdcOffsetDateTimeCodec,
        AnyAccessor,
    )

/** Like [DefaultJdbcStreamState], but it validates the partitions of tracked tables. */
class MsSqlServerJdbcStreamState(
    private val base: DefaultJdbcStreamState,
) : JdbcStreamState<DefaultJdbcSharedState> by base {

    /** When the current change version was read, in terms of [System.nanoTime]. */
    @Volatile var versionReadAt: Long? = null

    /**
     * Whether the rows of all the changes up to the version at [versionReadAt] can be read. With
     * READ_COMMITTED_SNAPSHOT, CHANGE_TRACKING_CURRENT_VERSION() was seen to return a version up to
     * 150 microseconds before a reader gets the rows of its transaction. A read in between misses
     * them, and so do all the next ones, which start from that version.
     *
     * The partitions don't acquire any resources until then, so that other streams can have them.
     */
    fun isVersionVisible(): Boolean =
        System.nanoTime() - versionReadAt!! >= VERSION_VISIBILITY_MARGIN.toNanos()

    /** Called after all the rows of the partition were read and before its checkpoint. */
    override fun validatePartition(
        partition: JdbcPartition<*>,
        jdbcConnectionFactory: JdbcConnectionFactory,
    ) {
        if (partition !is MsSqlServerChangeTrackingPartition) return
        val configuration = sharedState.configuration as MsSqlServerSourceConfiguration
        jdbcConnectionFactory
            .get()
            .use { queryLiveChangeData(it, stream.id) }
            .validateAfterRead(
                partition.initialState,
                isSnapshot = partition is MsSqlServerJdbcChangeTrackingSnapshotPartition,
                configuration.incrementalReplicationConfiguration
                    as ChangeTrackingIncrementalConfiguration,
            )
        if (partition is MsSqlServerJdbcChangeTrackingPartition) partition.logSummary()
    }
}

/**
 * Like the CDK's default factories, except that the changes of a tracked table are always read in
 * one piece. In particular the table isn't sampled first: it may be empty and still have deletes.
 */
@Singleton
@Primary
class MsSqlServerJdbcPartitionsCreatorFactory<
    A : JdbcSharedState,
    S : JdbcStreamState<A>,
    P : JdbcPartition<S>,
>(
    partitionFactory: JdbcPartitionFactory<A, S, P>,
    @Value("\${$MODE_PROPERTY}") mode: String,
) : JdbcPartitionsCreatorFactory<A, S, P>(partitionFactory) {
    private val isSequential: Boolean = mode == "sequential"

    /**
     * The first partition of a tracked table can't be made without a connection, and all the
     * streams start at once. The CDK closes what is acquired here before the partitions need
     * anything themselves. It doesn't say which stream or partition it is for, so that all of them
     * take turns.
     */
    override fun tryAcquireResources(): PartitionsCreatorFactory.TryAcquireResourcesResult {
        val sharedState: A = partitionFactory.sharedState
        val configuration = sharedState.configuration as MsSqlServerSourceConfiguration
        if (
            configuration.incrementalReplicationConfiguration
                !is ChangeTrackingIncrementalConfiguration
        ) {
            return PartitionsCreatorFactory.TryAcquireResourcesResult.NO_RESOURCES_NEEDED
        }
        val acquired: AcquiredResources =
            sharedState.tryAcquireResourcesForCreatorFactory()
                ?: return PartitionsCreatorFactory.TryAcquireResourcesResult.RetryLater
        return PartitionsCreatorFactory.TryAcquireResourcesResult.ReadyToRun(acquired)
    }

    override fun partitionsCreator(partition: P): JdbcPartitionsCreator<A, S, P> {
        if (isSequential) {
            // It takes an emptied table for one without changes, and the deletes would be lost.
            if (partition is MsSqlServerChangeTrackingPartition) {
                throw SystemErrorException(
                    "Change Tracking does not work with the sequential mode of $MODE_PROPERTY.",
                )
            }
            return JdbcSequentialPartitionsCreator(partition, partitionFactory)
        }
        return when (partition) {
            is MsSqlServerJdbcChangeTrackingSnapshotStartPartition ->
                object : JdbcPartitionsCreator<A, S, P>(partition, partitionFactory) {
                    override suspend fun run(): List<PartitionReader> =
                        listOf(CheckpointOnlyPartitionReader())
                }
            is MsSqlServerJdbcChangeTrackingPartition ->
                object : JdbcPartitionsCreator<A, S, P>(partition, partitionFactory) {
                    override suspend fun run(): List<PartitionReader> =
                        listOf(JdbcNonResumablePartitionReader(partition))
                }
            else -> JdbcConcurrentPartitionsCreator(partition, partitionFactory)
        }
    }
}
