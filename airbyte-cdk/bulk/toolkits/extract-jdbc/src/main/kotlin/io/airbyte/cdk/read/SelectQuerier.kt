/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.read

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.data.JsonEncoder
import io.airbyte.cdk.data.NullCodec
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.NonEmittedField
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.JdbcFieldType
import io.airbyte.cdk.output.sockets.FieldValueEncoder
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.DefaultImplementation
import jakarta.inject.Singleton
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.SocketException
import java.nio.channels.ClosedChannelException
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.SQLFeatureNotSupportedException
import java.sql.SQLNonTransientConnectionException
import java.sql.SQLRecoverableException
import java.sql.SQLTimeoutException
import java.sql.SQLTransientConnectionException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

@DefaultImplementation(JdbcSelectQuerier::class)
interface SelectQuerier {
    fun executeQuery(
        q: SelectQuery,
        parameters: Parameters = Parameters(),
    ): Result

    data class Parameters(
        /** When set, the [ObjectNode] in the [Result] is reused; take care with this! */
        val reuseResultObject: Boolean,
        /** JDBC [PreparedStatement] fetchSize value. */
        val statementFetchSize: Int?,
        /** JDBC [ResultSet] fetchSize value. */
        val resultSetFetchSize: Int?,
    ) {
        constructor(
            reuseResultObject: Boolean = false,
            fetchSize: Int? = null,
        ) : this(reuseResultObject, fetchSize, fetchSize)
    }

    interface Result : Iterator<ResultRow>, AutoCloseable

    interface ResultRow {
        val data: NativeRecordPayload
        val changes: Map<EmittedField, FieldValueChange>
        val nonEmittedData: NativeRecordPayload
    }
}

/** Default implementation of [SelectQuerier]. */
@Singleton
class JdbcSelectQuerier(
    private val jdbcConnectionFactory: JdbcConnectionFactory,
) : SelectQuerier {
    override fun executeQuery(
        q: SelectQuery,
        parameters: SelectQuerier.Parameters,
    ): SelectQuerier.Result = Result(jdbcConnectionFactory, q, parameters)

    data class ResultRow(
        override val data: NativeRecordPayload = mutableMapOf(),
        override var changes: MutableMap<EmittedField, FieldValueChange> = mutableMapOf(),
        override var nonEmittedData: NativeRecordPayload = mutableMapOf(),
    ) : SelectQuerier.ResultRow

    class Result(
        val jdbcConnectionFactory: JdbcConnectionFactory,
        val q: SelectQuery,
        val parameters: SelectQuerier.Parameters,
    ) : SelectQuerier.Result {
        private val log = KotlinLogging.logger {}

        var conn: Connection? = null
        var stmt: PreparedStatement? = null
        var rs: ResultSet? = null
        val reusable: ResultRow? = ResultRow().takeIf { parameters.reuseResultObject }

        init {
            log.info { "Querying ${q.sql}" }
            try {
                initQueryExecution()
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

        var isReady = false
        var hasNext = false
        var hasLoggedResultsReceived = false
        var hasLoggedException = false

        /** Initializes a connection and readies the resultset. */
        fun initQueryExecution() {
            conn = jdbcConnectionFactory.get()
            stmt = conn!!.prepareStatement(q.sql)
            parameters.statementFetchSize?.let { fetchSize: Int ->
                log.info { "Setting Statement fetchSize to $fetchSize." }
                stmt!!.fetchSize = fetchSize
            }
            var paramIdx = 1
            for (binding in q.bindings) {
                log.info { "Setting parameter #$paramIdx to $binding." }
                binding.type.set(stmt!!, paramIdx, binding.value)
                paramIdx++
            }
            rs = stmt!!.executeQuery()
            parameters.resultSetFetchSize?.let { fetchSize: Int ->
                log.info { "Setting ResultSet fetchSize to $fetchSize." }
                rs!!.fetchSize = fetchSize
            }
        }

        override fun hasNext(): Boolean {
            // hasNext() is idempotent
            if (isReady) return hasNext
            // Advance to the next row to become ready again.
            hasNext = rs!!.next()
            if (!hasLoggedResultsReceived) {
                log.info { "Received results from server." }
                hasLoggedResultsReceived = true
            }
            if (!hasNext) {
                close()
            }
            isReady = true
            return hasNext
        }

        override fun next(): SelectQuerier.ResultRow {
            // Ensure that the current row in the ResultSet hasn't been read yet; advance if
            // necessary.
            if (!hasNext()) throw NoSuchElementException()
            // Read the current row in the ResultSet
            val resultRow: ResultRow = reusable ?: ResultRow()
            resultRow.changes.clear()
            var colIdx = 1

            for (column in q.columns) {
                log.debug { "Getting value #$colIdx for $column." }
                val jdbcFieldType: JdbcFieldType<*> = column.type as JdbcFieldType<*>
                try {
                    if (column is NonEmittedField) {
                        @Suppress("UNCHECKED_CAST") // TODO: See if we can avoid an unchecked cast
                        resultRow.nonEmittedData[column.id] =
                            FieldValueEncoder(
                                jdbcFieldType.jdbcGetter.get(rs!!, colIdx),
                                jdbcFieldType.jsonEncoder as JsonEncoder<in Any?>,
                            )
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        resultRow.data[column.id] =
                            FieldValueEncoder(
                                jdbcFieldType.jdbcGetter.get(rs!!, colIdx),
                                jdbcFieldType.jsonEncoder as JsonEncoder<in Any?>,
                            )
                    }
                } catch (e: Exception) {
                    // A value which cannot be converted becomes a null value with a field change.
                    // A failure of the connection or of the result set is not a conversion
                    // failure: the remaining columns would fail too, and the row would be
                    // emitted with null values in them. Fail the read instead.
                    if (isUnrecoverableReadFailure(e) || isAnyHandleClosed()) {
                        throw e
                    }
                    // A value which is not emitted is read to record the position of the read.
                    // Nothing can stand in for it: neither a null value nor the value of the
                    // previous row, which a reused result object would still hold.
                    if (column is NonEmittedField) {
                        throw SystemErrorException(
                            "The value of column '${column.id}' could not be read. " +
                                "This value is required to record the position of the read.",
                            e,
                        )
                    }
                    if (!hasLoggedException) {
                        log.warn(e) { "Error deserializing value in column $column." }
                        hasLoggedException = true
                    } else {
                        log.debug(e) { "Error deserializing value in column $column." }
                    }
                    if (column is EmittedField) {
                        resultRow.changes[column] = FieldValueChange.RETRIEVAL_FAILURE_TOTAL
                        resultRow.data[column.id] =
                            FieldValueEncoder(
                                null,
                                NullCodec, // Use NullCodec for null values
                            ) // Use NullCodec for null values
                    }
                }
                colIdx++
            }
            // Flag that the current row has been read before returning.
            isReady = false
            return resultRow
        }

        /**
         * Returns true if the [ResultSet], its [PreparedStatement] or its [Connection] report that
         * they are closed. This is checked after a value of the current row failed to be read, to
         * catch the failures which [isUnrecoverableReadFailure] cannot recognize: some drivers
         * report a lost connection or a closed result set without any SQLState.
         */
        private fun isAnyHandleClosed(): Boolean =
            reportsClosed { rs?.isClosed } ||
                reportsClosed { stmt?.isClosed } ||
                reportsClosed { conn?.isClosed }

        private inline fun reportsClosed(isClosed: () -> Boolean?): Boolean =
            try {
                // A handle which is null has been closed by close().
                isClosed() ?: true
            } catch (_: SQLFeatureNotSupportedException) {
                // The driver cannot tell: rely on the other checks.
                false
            } catch (_: UnsupportedOperationException) {
                false
            } catch (_: AbstractMethodError) {
                // Driver which predates JDBC 4.
                false
            } catch (_: Exception) {
                // An object which fails when it is asked whether it is closed is not usable.
                true
            }

        override fun close() {
            // close() is idempotent
            isReady = true
            hasNext = false
            try {
                if (rs != null) {
                    log.info { "Closing ${q.sql}" }
                    rs!!.close()
                }
            } finally {
                rs = null
                try {
                    stmt?.close()
                } finally {
                    stmt = null
                    try {
                        conn?.close()
                    } finally {
                        conn = null
                    }
                }
            }
        }
    }
}

private const val MAX_EXAMINED_EXCEPTIONS = 64

/**
 * Returns true if [e], thrown while a value was read from a [ResultSet], means that the connection
 * or the result set can no longer be used, as opposed to a value which cannot be converted.
 *
 * [e] is examined along with its causes and the exceptions chained by
 * [SQLException.getNextException], and their causes in turn. Any of the following is unrecoverable:
 * - a [SQLException] with a SQLState of class `08` (connection exception),
 * - the JDBC exception classes for a failed connection or an expired timeout,
 * - an I/O exception of the kinds raised by a socket or a channel,
 * - an interruption or a cancellation.
 *
 * A plain [java.io.IOException] is deliberately not in this list, because drivers and getters also
 * use it for values which cannot be decoded: malformed character data or malformed JSON, for
 * example.
 */
internal fun isUnrecoverableReadFailure(e: Throwable): Boolean {
    val pending = ArrayDeque<Throwable>()
    pending.add(e)
    // The number of exceptions examined is bounded, which also guards against cycles.
    var examined = 0
    while (pending.isNotEmpty() && examined++ < MAX_EXAMINED_EXCEPTIONS) {
        val current: Throwable = pending.removeFirst()
        if (current.isUnrecoverable()) return true
        current.cause?.let { pending.add(it) }
        if (current is SQLException) {
            current.nextException?.let { pending.add(it) }
        }
    }
    return false
}

private fun Throwable.isUnrecoverable(): Boolean =
    when (this) {
        is SQLRecoverableException,
        is SQLNonTransientConnectionException,
        is SQLTransientConnectionException,
        is SQLTimeoutException -> true
        is SQLException -> sqlState?.startsWith("08") == true
        is SocketException,
        is InterruptedIOException,
        is EOFException,
        is SSLException,
        is ClosedChannelException -> true
        is InterruptedException,
        is CancellationException -> true
        else -> false
    }

private val throwNoResultsIllegalState = {
    throw IllegalStateException("Query unexpectedly produced no results")
}
private val throwMultipleResultsIllegalState = {
    throw IllegalStateException("Query unexpectedly produced multiple results")
}

/**
 * Convenience function for executing a query that is expected to return exactly one row and
 * extracting a single value from that row.
 *
 * @param jdbcConnectionFactory Factory for creating JDBC connections
 * @param query SQL query string to execute (should return exactly one row)
 * @param bindParameters Optional lambda to bind parameters to the PreparedStatement before
 *   execution
 * @param withResultSet Lambda function to process the ResultSet and extract the desired value
 * @param noResultsCase Lambda to execute if the query returns no results
 * @param multipleResultsCase Lambda to execute if the query returns multiple results
 * @return The value extracted from the single result row using the withRS function
 */
fun <T> querySingleValue(
    jdbcConnectionFactory: JdbcConnectionFactory,
    query: String,
    bindParameters: ((PreparedStatement) -> Unit)? = null,
    withResultSet: (ResultSet) -> T,
    noResultsCase: () -> Unit = throwNoResultsIllegalState,
    multipleResultsCase: () -> Unit = throwMultipleResultsIllegalState,
): T {
    jdbcConnectionFactory.get().use { connection ->
        connection.prepareStatement(query).use { stmt ->
            bindParameters?.invoke(stmt)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) {
                    noResultsCase()
                    // if non-throwing noResultsCase was supplied, we still need to throw
                    throwNoResultsIllegalState()
                }
                if (!rs.isLast) {
                    multipleResultsCase()
                    // if non-throwing multipleResultsCase was supplied, we still need to throw
                    throwMultipleResultsIllegalState()
                }
                return withResultSet(rs)
            }
        }
    }
}
