/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.StreamIdentifier
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.models.v0.SyncMode
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import jakarta.inject.Provider
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.ResultSet
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * A table with Change Tracking enabled. SQL Server only allows that on a table with a physical
 * primary key.
 */
data class ChangeTrackedTable(
    val objectId: Int,
    /** Changes every time tracking is switched off and on, unlike [objectId]. */
    val sideTableId: Int,
    /** Moves when the table is truncated. */
    val beginVersion: Long,
    /** Reads 0, not null, when [canViewChanges] is false. */
    val minValidVersion: Long?,
    /** Of the primary key columns, which is all that the change data needs. */
    val canSelect: Boolean,
    val canViewChanges: Boolean,
    val primaryKey: List<String>,
    /**
     * The columns of [primaryKey] in which SQL Server considers some values equal which are emitted
     * differently, for example `abc` and `ABC`, or the same instant at two time zone offsets.
     */
    val respellableKeys: Set<String> = emptySet(),
)

/**
 * Queries the metadata of every table with Change Tracking enabled in the database, or only of
 * [table] when it is set.
 */
fun queryChangeTrackedTables(
    conn: Connection,
    table: StreamIdentifier? = null,
): Map<StreamIdentifier, ChangeTrackedTable> {
    val tables = mutableMapOf<StreamIdentifier, ChangeTrackedTable>()
    conn.prepareStatement(CHANGE_TRACKED_TABLES_QUERY).use { stmt ->
        stmt.setString(1, table?.quoted())
        stmt.setString(2, table?.quoted())
        stmt.executeQuery().use { rs: ResultSet ->
            while (rs.next()) {
                val id: StreamIdentifier = rs.streamIdentifier()
                val primaryKeyColumn: String = rs.getString("column_name")
                val canSelect: Boolean = rs.getBoolean("can_select")
                val respellableKeys: Set<String> =
                    if (rs.getString("system_type_name") in RESPELLABLE_TYPES)
                        setOf(primaryKeyColumn)
                    else emptySet()
                val known: ChangeTrackedTable? = tables[id]
                tables[id] =
                    known?.copy(
                        canSelect = known.canSelect && canSelect,
                        primaryKey = known.primaryKey + primaryKeyColumn,
                        respellableKeys = known.respellableKeys + respellableKeys,
                    )
                        ?: ChangeTrackedTable(
                            objectId = rs.getInt("object_id"),
                            sideTableId = rs.getInt("side_table_id"),
                            beginVersion = rs.getLong("begin_version"),
                            minValidVersion =
                                rs.getLong("min_valid_version").takeUnless { rs.wasNull() },
                            canSelect = canSelect,
                            canViewChanges = rs.getBoolean("can_view_changes"),
                            primaryKey = listOf(primaryKeyColumn),
                            respellableKeys = respellableKeys,
                        )
            }
        }
    }
    return tables
}

/** The columns of a table and whether they are nullable, by name. */
fun queryColumns(
    conn: Connection,
    objectId: Int,
): Map<String, Pair<ChangeTrackingSchema.Column, Boolean>> =
    conn.prepareStatement(COLUMNS_QUERY).use { stmt ->
        stmt.setInt(1, objectId)
        stmt.executeQuery().use { rs: ResultSet ->
            buildMap {
                while (rs.next()) {
                    val name: String = rs.getString("name")
                    val type: String = rs.getString("type_name")
                    val column = ChangeTrackingSchema.Column(rs.getInt("column_id"), name, type)
                    put(name, column to rs.getBoolean("is_nullable"))
                }
            }
        }
    }

fun queryViews(conn: Connection): Set<StreamIdentifier> =
    conn.createStatement().use { stmt ->
        stmt.executeQuery(VIEWS_QUERY).use { rs: ResultSet ->
            buildSet { while (rs.next()) add(rs.streamIdentifier()) }
        }
    }

fun StreamIdentifier.quoted(): String =
    listOfNotNull(namespace, name).joinToString(".") { it.quoted() }

private fun ResultSet.streamIdentifier(): StreamIdentifier =
    StreamIdentifier.from(
        StreamDescriptor()
            .withName(getString("table_name"))
            .withNamespace(getString("table_schema")),
    )

/** The database settings which matter to Change Tracking. */
data class ChangeTrackingDatabase(
    val name: String,
    val userName: String,
    val isReadOnly: Boolean,
    val isReadCommittedSnapshotOn: Boolean,
    /** Null when Change Tracking is off for the database. */
    val retention: Duration?,
    /** [retention] in the words of SQL Server, for example `2 DAYS`. */
    val retentionSetting: String?,
    val isAutoCleanupOn: Boolean,
) {
    /** What to do when [retention] is null. */
    fun disabledMessage(): String =
        "Change Tracking is not enabled for database ${name.quoted()}. " +
            "Run `ALTER DATABASE ${name.quoted()} SET CHANGE_TRACKING = ON " +
            "(CHANGE_RETENTION = 7 DAYS, AUTO_CLEANUP = ON)`."

    /** Settings which work but put syncs at risk. */
    fun warnings(): List<String> = buildList {
        if (retention != null) {
            val isTooShort: Boolean = retention < RECOMMENDED_MIN_RETENTION
            // SQL Server puts back the default of an option which the statement leaves out.
            val statement =
                "ALTER DATABASE ${name.quoted()} SET CHANGE_TRACKING (CHANGE_RETENTION = " +
                    "${if (isTooShort) "7 DAYS" else retentionSetting}, AUTO_CLEANUP = ON)"
            if (isTooShort) {
                add(
                    "Change Tracking keeps the changes of database ${name.quoted()} for only " +
                        "$retentionSetting. A stream must be read again in full when its changes " +
                        "expire before they are synced. Run `$statement`.",
                )
            }
            if (!isAutoCleanupOn) {
                add(
                    "Change Tracking auto-cleanup is off for database ${name.quoted()}, so the " +
                        "tracked changes grow without limit. Run `$statement`.",
                )
            }
        }
        if (!isReadCommittedSnapshotOn) {
            add(
                "READ_COMMITTED_SNAPSHOT is off for database ${name.quoted()}, so syncs wait " +
                    "for every open transaction on the tables they read. Run `ALTER DATABASE " +
                    "${name.quoted()} SET READ_COMMITTED_SNAPSHOT ON`.",
            )
        }
    }

    companion object {
        val RECOMMENDED_MIN_RETENTION: Duration = Duration.ofDays(3)
    }
}

fun queryChangeTrackingDatabase(conn: Connection): ChangeTrackingDatabase =
    conn.createStatement().use { stmt ->
        stmt.executeQuery(CHANGE_TRACKING_DATABASE_QUERY).use { rs: ResultSet ->
            rs.next()
            val retentionPeriod: Long = rs.getLong("retention_period")
            val retentionUnits: String? = rs.getString("retention_period_units_desc")
            ChangeTrackingDatabase(
                name = rs.getString("database_name"),
                userName = rs.getString("user_name"),
                isReadOnly = rs.getString("updateability") == "READ_ONLY",
                isReadCommittedSnapshotOn = rs.getBoolean("is_read_committed_snapshot_on"),
                retention =
                    when (retentionUnits) {
                        "MINUTES" -> Duration.ofMinutes(retentionPeriod)
                        "HOURS" -> Duration.ofHours(retentionPeriod)
                        "DAYS" -> Duration.ofDays(retentionPeriod)
                        else -> null
                    },
                retentionSetting = retentionUnits?.let { "$retentionPeriod $it" },
                isAutoCleanupOn = rs.getBoolean("is_auto_cleanup_on"),
            )
        }
    }

/** Null when Change Tracking is off for the database. */
fun queryChangeTrackingCurrentVersion(conn: Connection): Long? =
    conn.createStatement().use { stmt ->
        stmt.executeQuery("SELECT CHANGE_TRACKING_CURRENT_VERSION()").use { rs: ResultSet ->
            rs.next()
            rs.getLong(1).takeUnless { rs.wasNull() }
        }
    }

/**
 * The change version which the rows of each stream carry as their cursor by default. Set by the
 * partition factory before a read starts, read by the record decorator. All the rows of a snapshot
 * have the default, while a change row has its own version.
 */
@Singleton
class MsSqlServerSnapshotVersions {
    private val versions = ConcurrentHashMap<StreamIdentifier, Long>()

    operator fun set(streamID: StreamIdentifier, version: Long) {
        check(version >= 0) { "Invalid change version $version for stream $streamID." }
        versions[streamID] = version
    }

    /** Fails rather than let a row out without a cursor: it would lose to older rows. */
    operator fun get(streamID: StreamIdentifier): Long =
        checkNotNull(versions[streamID]) { "No change version is set for stream $streamID." }
}

/**
 * Not float and real, although they have two zeros: destinations also consider these equal. The
 * values of varbinary are equal when they differ in the number of zeros at the end. A table with a
 * sql_variant key can only be synced without Change Tracking, because discover finds no key in it.
 */
private val RESPELLABLE_TYPES: Set<String> =
    setOf(
        "char",
        "varchar",
        "nchar",
        "nvarchar",
        "varbinary",
        "datetimeoffset",
    )

private const val CHANGE_TRACKED_TABLES_QUERY =
    """
        SELECT
            s.name AS table_schema,
            t.name AS table_name,
            t.object_id,
            it.object_id AS side_table_id,
            ct.begin_version,
            CHANGE_TRACKING_MIN_VALID_VERSION(t.object_id) AS min_valid_version,
            -- With a column, because the user may have been granted SELECT on some columns only. The
            -- result is wrong for special characters in the name of the column if it isn't quoted.
            HAS_PERMS_BY_NAME(
                QUOTENAME(s.name) + N'.' + QUOTENAME(t.name), 'OBJECT', 'SELECT',
                QUOTENAME(c.name), 'COLUMN'
            ) AS can_select,
            HAS_PERMS_BY_NAME(
                QUOTENAME(s.name) + N'.' + QUOTENAME(t.name), 'OBJECT', 'VIEW CHANGE TRACKING'
            ) AS can_view_changes,
            c.name AS column_name,
            -- Also for a column of an alias type.
            TYPE_NAME(c.system_type_id) AS system_type_name
        FROM
            sys.change_tracking_tables ct
        INNER JOIN
            sys.tables t ON t.object_id = ct.object_id
        INNER JOIN
            sys.schemas s ON s.schema_id = t.schema_id
        INNER JOIN
            sys.indexes i ON i.object_id = t.object_id AND i.is_primary_key = 1
        INNER JOIN
            sys.index_columns ic
            ON ic.object_id = i.object_id AND ic.index_id = i.index_id AND ic.key_ordinal > 0
        INNER JOIN
            sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
        INNER JOIN
            sys.internal_tables it
            ON it.parent_object_id = t.object_id AND it.internal_type = 209  -- CHANGE_TRACKING
        WHERE
            ? IS NULL OR t.object_id = OBJECT_ID(?)
        ORDER BY
            t.object_id, ic.key_ordinal
    """

private const val COLUMNS_QUERY =
    """
        SELECT
            c.column_id,
            c.name,
            -- The system type of an alias type. A CLR type such as geography only has a user type.
            COALESCE(TYPE_NAME(c.system_type_id), TYPE_NAME(c.user_type_id)) +
                -- What the values depend on.
                CASE TYPE_NAME(c.system_type_id)
                    WHEN 'decimal' THEN CONCAT('(', c.precision, ',', c.scale, ')')
                    WHEN 'numeric' THEN CONCAT('(', c.precision, ',', c.scale, ')')
                    WHEN 'time' THEN CONCAT('(', c.scale, ')')
                    WHEN 'datetime2' THEN CONCAT('(', c.scale, ')')
                    WHEN 'datetimeoffset' THEN CONCAT('(', c.scale, ')')
                    WHEN 'char' THEN CONCAT('(', c.max_length, ')')
                    WHEN 'nchar' THEN CONCAT('(', c.max_length / 2, ')')
                    WHEN 'binary' THEN CONCAT('(', c.max_length, ')')
                    -- The length of max is -1, and half of it 0.
                    WHEN 'varchar' THEN REPLACE(CONCAT('(', c.max_length, ')'), '-1', 'max')
                    WHEN 'nvarchar' THEN REPLACE(CONCAT('(', c.max_length / 2, ')'), '(0)', '(max)')
                    WHEN 'varbinary' THEN REPLACE(CONCAT('(', c.max_length, ')'), '-1', 'max')
                    ELSE ''
                END AS type_name,
            c.is_nullable
        FROM sys.columns c
        WHERE c.object_id = ?
        ORDER BY c.column_id
    """

private const val VIEWS_QUERY =
    """
        SELECT s.name AS table_schema, v.name AS table_name
        FROM sys.views v
        INNER JOIN sys.schemas s ON s.schema_id = v.schema_id
    """

// On Azure SQL Database, DB_ID() can differ from the database_id in sys.databases.
private const val CHANGE_TRACKING_DATABASE_QUERY =
    """
        SELECT
            DB_NAME() AS database_name,
            USER_NAME() AS user_name,
            CAST(DATABASEPROPERTYEX(DB_NAME(), 'Updateability') AS NVARCHAR(128)) AS updateability,
            d.is_read_committed_snapshot_on,
            ct.retention_period,
            ct.retention_period_units_desc,
            ct.is_auto_cleanup_on
        FROM
            sys.databases d
        LEFT JOIN
            sys.change_tracking_databases ct ON ct.database_id IN (d.database_id, DB_ID())
        WHERE
            d.name = DB_NAME()
    """

/**
 * The catalog may leave out the cursor field of a stream which has a source-defined cursor, but the
 * CDK then doesn't decorate its records, and their cursor and deletion time would be dropped.
 */
@Singleton
class MsSqlServerChangeTrackingCatalogListener(
    private val configuration: Provider<MsSqlServerSourceConfiguration>,
) : BeanCreatedEventListener<ConfiguredAirbyteCatalog> {
    override fun onCreated(
        event: BeanCreatedEvent<ConfiguredAirbyteCatalog>,
    ): ConfiguredAirbyteCatalog {
        for (configuredStream in event.bean.streams) {
            if (
                configuredStream.syncMode == SyncMode.INCREMENTAL &&
                    configuredStream.stream.sourceDefinedCursor == true &&
                    configuredStream.cursorField.isNullOrEmpty() &&
                    configuration.get().incrementalReplicationConfiguration is
                        ChangeTrackingIncrementalConfiguration
            ) {
                configuredStream.cursorField =
                    listOf(MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.id)
            }
        }
        return event.bean
    }
}
