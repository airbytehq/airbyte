/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.TransientErrorException
import java.sql.Connection

/** What SQL Server has at the moment of the changes of a table. */
class MsSqlServerLiveChangeData(
    val currentVersion: Long,
    /** When [currentVersion] was read, in terms of [System.nanoTime]. */
    val currentVersionReadAt: Long,
    val minValidVersion: Long,
    val table: ChangeTrackedTable,
    val tableName: String,
    val database: ChangeTrackingDatabase,
) {
    /**
     * Returns why the changes after [saved] can't all be read any more, or null when they can.
     *
     * The minimum valid version isn't enough to know. It may stay the same when the table is
     * truncated, or when tracking is disabled and enabled again, although changes are lost.
     */
    fun findInvalid(saved: MsSqlServerChangeTrackingStateValue, isSnapshot: Boolean): String? {
        if (saved.changeVersion > currentVersion) {
            // Reading the table again wouldn't help: the rows which are already in the destination
            // have a higher cursor and would be kept.
            throw ConfigErrorException(
                "The last sync of table $tableName ended at change version " +
                    "${saved.changeVersion}, but the current version of database " +
                    "${database.name.quoted()} is $currentVersion. This happens when the " +
                    "database is restored from a backup or fails over with data loss. " +
                    REFRESH_STREAM,
            )
        }
        val isExpired: Boolean = minValidVersion > saved.changeVersion
        val reason: String =
            when {
                table.objectId != saved.schema.objectId -> "the table was dropped and created again"
                table.sideTableId != saved.schema.sideTableId ->
                    "Change Tracking was disabled and enabled again on the table"
                table.beginVersion != saved.schema.beginVersion -> "the table was truncated"
                isExpired && isSnapshot ->
                    // Reading the table again would take as long and fail in the same way.
                    throw ConfigErrorException(
                        "SQL Server removed changes of table $tableName before the whole table " +
                            "was read: the read started at change version ${saved.changeVersion} " +
                            "and the minimum valid version is now $minValidVersion. The change " +
                            "retention of ${database.retentionSetting} is shorter than the time " +
                            "since that read started. Raise the retention with `ALTER DATABASE " +
                            "${database.name.quoted()} SET CHANGE_TRACKING (CHANGE_RETENTION = " +
                            "<number> DAYS, AUTO_CLEANUP = ON)`, then refresh the stream and " +
                            "remove its existing records.",
                    )
                isExpired ->
                    "they are older than the change retention of ${database.retentionSetting}"
                else -> return null
            }
        return "Cannot read the changes of table $tableName made after version " +
            "${saved.changeVersion}, because $reason. The minimum valid version is now " +
            "$minValidVersion."
    }

    fun invalidVersionError(problem: String): ConfigErrorException =
        ConfigErrorException(
            "$problem $REFRESH_STREAM Or set Invalid Change Version Behavior to 'Re-sync data' to " +
                "have the table read again automatically; rows deleted in the meantime then " +
                "remain in the destination. If the changes expired, also sync more often or " +
                "raise the change retention.",
        )

    /** At this point the rows are already out, so all that can be done is not to checkpoint. */
    fun validateAfterRead(
        saved: MsSqlServerChangeTrackingStateValue,
        isSnapshot: Boolean,
        configuration: ChangeTrackingIncrementalConfiguration,
    ) {
        val problem: String = findInvalid(saved, isSnapshot) ?: return
        throw when (configuration.invalidChangeVersionBehavior) {
            InvalidChangeVersionBehavior.FAIL_SYNC -> invalidVersionError(problem)
            InvalidChangeVersionBehavior.RESET_SYNC ->
                TransientErrorException(
                    "$problem The next attempt will read the whole table again.",
                )
        }
    }
}

/** Fails when the changes of the table can't be read at all. */
fun queryLiveChangeData(conn: Connection, stream: StreamIdentifier): MsSqlServerLiveChangeData {
    var live: MsSqlServerLiveChangeData = queryLiveChangeDataOnce(conn, stream)
    // The table was truncated after the current version was read, and before the rest was. A
    // snapshot can't start from that version, as it would look expired.
    repeat(MAX_VERSION_RETRIES) {
        if (live.minValidVersion <= live.currentVersion) return live
        live = queryLiveChangeDataOnce(conn, stream)
    }
    return live
}

private const val MAX_VERSION_RETRIES = 5

private fun queryLiveChangeDataOnce(
    conn: Connection,
    stream: StreamIdentifier,
): MsSqlServerLiveChangeData {
    val database: ChangeTrackingDatabase = queryChangeTrackingDatabase(conn)
    // Alone in its round trip, never in a batch with a read which depends on it: see
    // [MsSqlServerJdbcStreamState.isVersionVisible].
    val currentVersion: Long =
        queryChangeTrackingCurrentVersion(conn)
            ?: throw ConfigErrorException(database.disabledMessage())
    val currentVersionReadAt: Long = System.nanoTime()
    check(currentVersion >= 0) { "Invalid change version $currentVersion." }
    val tableName: String = stream.quoted()
    val table: ChangeTrackedTable? = queryChangeTrackedTables(conn, stream).values.singleOrNull()
    val minValidVersion: Long =
        table?.minValidVersion
            ?: throw ConfigErrorException(
                "Change Tracking is not enabled for table $tableName. Run `ALTER TABLE " +
                    "$tableName ENABLE CHANGE_TRACKING`. To sync the table with a cursor column " +
                    "instead, refresh the source schema and choose one.",
            )
    // The minimum valid version of such a table is 0, which looks as if nothing had expired.
    if (!table.canViewChanges) {
        val userName: String = database.userName.quoted()
        throw ConfigErrorException(
            "User $userName does not have the VIEW CHANGE TRACKING permission on $tableName. " +
                "Run `GRANT VIEW CHANGE TRACKING ON $tableName TO $userName`.",
        )
    }
    return MsSqlServerLiveChangeData(
        currentVersion,
        currentVersionReadAt,
        minValidVersion,
        table,
        tableName,
        database,
    )
}
