/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.read

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.discover.DataField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.NonEmittedField
import io.airbyte.cdk.h2.H2TestFixture
import io.airbyte.cdk.h2source.H2SourceConfiguration
import io.airbyte.cdk.h2source.H2SourceConfigurationFactory
import io.airbyte.cdk.h2source.H2SourceConfigurationSpecification
import io.airbyte.cdk.jdbc.IntFieldType
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.LocalDateFieldType
import io.airbyte.cdk.jdbc.LocalDateTimeFieldType
import io.airbyte.cdk.jdbc.StringFieldType
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.output.sockets.toJson
import io.airbyte.cdk.util.Jsons
import java.io.EOFException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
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
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class JdbcSelectQuerierTest {
    val h2 = H2TestFixture()

    init {
        h2.execute(
            """
            |CREATE TABLE kv (
            |k INT PRIMARY KEY, 
            |v VARCHAR(60))
            |"""
                .trimMargin()
                .replace('\n', ' '),
        )
        h2.execute("INSERT INTO kv (k, v) VALUES (1, 'foo'), (2, 'bar'), (3, NULL);")
    }

    val columns: List<EmittedField> =
        listOf(EmittedField("k", IntFieldType), EmittedField("v", StringFieldType))

    @Test
    fun testVanilla() {
        runTest(
            SelectQuery("SELECT k, v FROM kv", columns, listOf()),
            """{"k":1, "v":"foo"}""",
            """{"k":2, "v":"bar"}""",
            """{"k":3, "v":null}""",
        )
    }

    @Test
    fun testBindings() {
        runTest(
            SelectQuery(
                "SELECT k, v FROM kv WHERE k < ?",
                columns,
                listOf(SelectQuery.Binding(Jsons.numberNode(2), IntFieldType)),
            ),
            """{"k":1, "v":"foo"}""",
        )
        runTest(
            SelectQuery(
                "SELECT k, v FROM kv WHERE k > ? AND k < ?",
                columns,
                listOf(
                    SelectQuery.Binding(Jsons.numberNode(1), IntFieldType),
                    SelectQuery.Binding(Jsons.numberNode(3), IntFieldType),
                ),
            ),
            """{"k":2, "v":"bar"}""",
        )
    }

    @Test
    fun testProjection() {
        runTest(
            SelectQuery("SELECT v FROM kv", columns.drop(1), listOf()),
            """{"v":"foo"}""",
            """{"v":"bar"}""",
            """{"v":null}""",
        )
    }

    @Test
    fun testTemporalAccessorsPreserveNullAndFlagConversionFailures() {
        h2.execute("CREATE TABLE temporal (k INT PRIMARY KEY, d DATE, t TIMESTAMP)")
        h2.execute(
            """
            INSERT INTO temporal (k, d, t) VALUES
                (1, '2024-03-01', '2024-03-01 01:02:03'),
                (2, NULL, NULL),
                (3, '0001-01-01', '0001-01-01 00:00:00'),
                (4, '0002-02-02', '0002-02-02 00:00:00')
            """,
        )

        val configPojo =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val config = H2SourceConfigurationFactory().make(configPojo)
        val connectionFactory =
            object : JdbcConnectionFactory(config) {
                override fun get(): Connection = wrapTemporalTestConnection(super.get())
            }
        val dateField = EmittedField("d", LocalDateFieldType)
        val timestampField = EmittedField("t", LocalDateTimeFieldType)
        val querier = JdbcSelectQuerier(connectionFactory)
        val rows =
            querier
                .executeQuery(
                    SelectQuery(
                        "SELECT k, d, t FROM temporal ORDER BY k",
                        listOf(EmittedField("k", IntFieldType), dateField, timestampField),
                        listOf(),
                    ),
                )
                .use { result ->
                    result
                        .asSequence()
                        .map { row ->
                            QuerierRowSnapshot(
                                row.data.mapValues { (_, value) -> value.fieldValue },
                                row.changes.toMap(),
                            )
                        }
                        .toList()
                }

        Assertions.assertEquals(4, rows.size)
        Assertions.assertEquals(LocalDate.of(2024, 3, 1), rows[0].data["d"])
        Assertions.assertEquals(LocalDateTime.of(2024, 3, 1, 1, 2, 3), rows[0].data["t"])
        Assertions.assertEquals(emptyMap<EmittedField, FieldValueChange>(), rows[0].changes)

        Assertions.assertNull(rows[1].data["d"])
        Assertions.assertNull(rows[1].data["t"])
        Assertions.assertEquals(emptyMap<EmittedField, FieldValueChange>(), rows[1].changes)

        Assertions.assertNull(rows[2].data["d"])
        Assertions.assertNull(rows[2].data["t"])
        Assertions.assertEquals(emptyMap<EmittedField, FieldValueChange>(), rows[2].changes)

        Assertions.assertNull(rows[3].data["d"])
        Assertions.assertNull(rows[3].data["t"])
        Assertions.assertEquals(
            mapOf(
                dateField to FieldValueChange.RETRIEVAL_FAILURE_TOTAL,
                timestampField to FieldValueChange.RETRIEVAL_FAILURE_TOTAL,
            ),
            rows[3].changes,
        )
    }

    /** Columns of the queries below: the key is read after the value. */
    val valueThenKey: List<EmittedField> = columns.reversed()
    val valueThenKeyQuery = SelectQuery("SELECT v, k FROM kv ORDER BY k", valueThenKey, listOf())

    @Test
    fun testConnectionLossMidRowFailsTheRead() {
        val connectionIsClosed = SQLException("The connection is closed.", "08S01")
        val faults = ReadFaults { row: Int, _: Int -> if (row == 2) throw connectionIsClosed }
        val rows = mutableListOf<QuerierRowSnapshot>()
        val thrown =
            Assertions.assertThrows(SQLException::class.java) {
                readInto(rows, faults, valueThenKeyQuery)
            }
        // The driver's exception is thrown as it is, and the row being read is not produced.
        Assertions.assertSame(connectionIsClosed, thrown)
        Assertions.assertEquals(listOf(snapshot(v = "foo", k = 1)), rows)
    }

    @Test
    fun testClosedHandleWithoutSqlStateFailsTheRead() {
        for (handle in ReadFaults.Handle.entries) {
            val resultSetIsClosed = SQLException("Invalid operation: result set is closed.")
            val faults = ReadFaults()
            faults.beforeGet = { row: Int, _: Int ->
                if (row == 2) {
                    faults.closed = handle
                    throw resultSetIsClosed
                }
            }
            val rows = mutableListOf<QuerierRowSnapshot>()
            val thrown =
                Assertions.assertThrows(
                    SQLException::class.java,
                    { readInto(rows, faults, valueThenKeyQuery) },
                    "closed $handle",
                )
            Assertions.assertSame(resultSetIsClosed, thrown, "closed $handle")
            Assertions.assertEquals(listOf(snapshot(v = "foo", k = 1)), rows, "closed $handle")
        }
    }

    @Test
    fun testConversionFailureYieldsNullAndKeepsReading() {
        // Also covers a driver which cannot tell whether a result set is closed.
        for (isClosedUnsupported in listOf(false, true)) {
            val faults = ReadFaults { row: Int, colIdx: Int ->
                if (row == 2 && colIdx == 1) {
                    throw SQLException("Value 'bar' can not be represented as java.lang.String")
                }
            }
            faults.resultSetIsClosedUnsupported = isClosedUnsupported
            val rows = mutableListOf<QuerierRowSnapshot>()
            readInto(rows, faults, valueThenKeyQuery)
            val expected =
                listOf(
                    snapshot(v = "foo", k = 1),
                    // The value is null and flagged, the next column of the row is read.
                    snapshot(v = null, k = 2, valueThenKey[0]),
                    // The next row is read.
                    snapshot(v = null, k = 3),
                )
            Assertions.assertEquals(expected, rows, "isClosedUnsupported=$isClosedUnsupported")
        }
    }

    @Test
    fun testConnectionLossAfterConversionFailureFailsTheRead() {
        val connectionLost = SQLRecoverableException("Closed Connection")
        val faults = ReadFaults { row: Int, colIdx: Int ->
            if (row == 2 && colIdx == 1) {
                throw SQLException("Value 'bar' can not be represented as java.lang.String")
            }
            if (row == 2 && colIdx == 2) throw connectionLost
        }
        val rows = mutableListOf<QuerierRowSnapshot>()
        val thrown =
            Assertions.assertThrows(SQLException::class.java) {
                readInto(rows, faults, valueThenKeyQuery)
            }
        Assertions.assertSame(connectionLost, thrown)
        Assertions.assertEquals(listOf(snapshot(v = "foo", k = 1)), rows)
    }

    @Test
    fun testUnrecoverableReadFailures() {
        val unrecoverable: List<Throwable> =
            listOf(
                // SQL Server, MySQL: the connection was lost.
                SQLException("The connection is closed.", "08S01"),
                // PostgreSQL: an I/O error on the connection.
                SQLException("An I/O error occurred", "08006", EOFException()),
                // Oracle: Closed Connection.
                SQLRecoverableException("Closed Connection", "08003", 17008),
                SQLNonTransientConnectionException("No operations allowed"),
                SQLTransientConnectionException("Connection is not available"),
                SQLTimeoutException("The query has timed out."),
                SQLException("Read failed", SocketException("Connection reset")),
                SQLException("Read failed", SocketTimeoutException("Read timed out")),
                SQLException("Read failed", SSLException("Connection reset")),
                RuntimeException(ClosedChannelException()),
                IllegalStateException(RuntimeException(EOFException())),
                SQLException("Batch failed").apply {
                    nextException = SQLException("Connection failure", "08006")
                },
                // The cause of a chained exception.
                SQLException("Batch failed").apply {
                    nextException = SQLException("Read failed", SocketException("Connection reset"))
                },
                // A chained exception of a cause.
                RuntimeException(
                    SQLException("Read failed").apply {
                        nextException = SQLException("Connection failure", "08006")
                    },
                ),
                InterruptedException(),
                SQLException("Interrupted", InterruptedException()),
                CancellationException(),
            )
        for (e in unrecoverable) {
            Assertions.assertTrue(isUnrecoverableReadFailure(e), e.toString())
        }
        val valueFailures: List<Throwable> =
            listOf(
                SQLException("Value '0000-00-00' can not be represented as java.sql.Date"),
                SQLException("Numeric value out of range", "22003"),
                // PostgreSQL: bytes which are not valid in the encoding of the database.
                SQLException("Invalid character data was found.", "22000", IOException()),
                // A getter which parses the value: Jackson's exceptions are I/O exceptions.
                Assertions.assertThrows(JsonProcessingException::class.java) {
                    ObjectMapper().readTree("{")
                },
                IOException("Malformed input"),
                DateTimeException("Invalid value for MonthOfYear"),
                NumberFormatException(),
                NullPointerException(),
                SQLFeatureNotSupportedException("getObject"),
                // A cycle of causes and chained exceptions.
                SQLException("Value out of range", "22003").also { first ->
                    val second = SQLException("Value out of range", "22003", first)
                    first.nextException = second
                    second.nextException = first
                },
            )
        for (e in valueFailures) {
            Assertions.assertFalse(isUnrecoverableReadFailure(e), e.toString())
        }
    }

    /**
     * Columns of the queries below: `v` is not emitted, it stands for a value which records the
     * position of the read, such as a row identifier. It is read before the key.
     */
    val positionField = NonEmittedField("v", StringFieldType)
    val keyField = EmittedField("k", IntFieldType)
    val positionThenKey: List<DataField> = listOf(positionField, keyField)
    val positionThenKeyQuery =
        SelectQuery("SELECT v, k FROM kv ORDER BY k", positionThenKey, listOf())
    val reuseResultObject = SelectQuerier.Parameters(reuseResultObject = true)
    val newResultObjects = SelectQuerier.Parameters(reuseResultObject = false)

    @Test
    fun testPositionValueFailureFailsTheReadWithReusedResultObject() {
        val conversionFailure =
            SQLException("Value 'bar' can not be represented as java.lang.String")
        val faults = ReadFaults { row: Int, colIdx: Int ->
            if (row == 2 && colIdx == 1) throw conversionFailure
        }
        val rows = mutableListOf<QuerierRowSnapshot>()
        val thrown: Exception? = readPositionsInto(rows, faults, reuseResultObject)
        // The second row is not produced: the result object still holds the position of the first
        // row, which must never be taken for the position of the second row.
        Assertions.assertEquals(listOf(positionSnapshot(v = "foo", k = 1)), rows)
        assertPositionReadFailure(conversionFailure, thrown)
    }

    @Test
    fun testPositionValueFailureOnFirstRowFailsTheRead() {
        for (parameters in listOf(reuseResultObject, newResultObjects)) {
            val conversionFailure =
                SQLException("Value 'foo' can not be represented as java.lang.String")
            val faults = ReadFaults { row: Int, colIdx: Int ->
                if (row == 1 && colIdx == 1) throw conversionFailure
            }
            val rows = mutableListOf<QuerierRowSnapshot>()
            val thrown: Exception? = readPositionsInto(rows, faults, parameters)
            // No row is produced without its position.
            Assertions.assertEquals(listOf<QuerierRowSnapshot>(), rows, "$parameters")
            assertPositionReadFailure(conversionFailure, thrown)
        }
    }

    @Test
    fun testPositionValueFailureFailsTheReadWithNewResultObjects() {
        val conversionFailure =
            SQLException("Value 'bar' can not be represented as java.lang.String")
        val faults = ReadFaults { row: Int, colIdx: Int ->
            if (row == 2 && colIdx == 1) throw conversionFailure
        }
        val rows = mutableListOf<QuerierRowSnapshot>()
        val thrown: Exception? = readPositionsInto(rows, faults, newResultObjects)
        // The second row is not produced without its position.
        Assertions.assertEquals(listOf(positionSnapshot(v = "foo", k = 1)), rows)
        assertPositionReadFailure(conversionFailure, thrown)
    }

    @Test
    fun testEmittedValueFailureNextToPositionValueYieldsNullAndKeepsReading() {
        for (parameters in listOf(reuseResultObject, newResultObjects)) {
            val faults = ReadFaults { row: Int, colIdx: Int ->
                if (row == 2 && colIdx == 2) {
                    throw SQLException("Value '2' can not be represented as java.lang.Integer")
                }
            }
            val rows = mutableListOf<QuerierRowSnapshot>()
            readInto(rows, faults, positionThenKeyQuery, parameters)
            val expected =
                listOf(
                    positionSnapshot(v = "foo", k = 1),
                    // The emitted value is null and flagged, the position is the one of this row.
                    positionSnapshot(v = "bar", k = null, keyField),
                    // The next row is read. A position which is read as null is not a failure.
                    positionSnapshot(v = null, k = 3),
                )
            Assertions.assertEquals(expected, rows, "$parameters")
        }
    }

    @Test
    fun testConnectionLossWhilePositionValueIsReadIsThrownAsItIs() {
        val connectionIsClosed = SQLException("The connection is closed.", "08S01")
        val faults = ReadFaults { row: Int, colIdx: Int ->
            if (row == 2 && colIdx == 1) throw connectionIsClosed
        }
        val rows = mutableListOf<QuerierRowSnapshot>()
        val thrown: Exception? = readPositionsInto(rows, faults, reuseResultObject)
        Assertions.assertSame(connectionIsClosed, thrown)
        Assertions.assertEquals(listOf(positionSnapshot(v = "foo", k = 1)), rows)
    }

    /** Runs [positionThenKeyQuery] like [readInto] and returns what ended the read, if any. */
    private fun readPositionsInto(
        rows: MutableList<QuerierRowSnapshot>,
        faults: ReadFaults,
        parameters: SelectQuerier.Parameters,
    ): Exception? =
        try {
            readInto(rows, faults, positionThenKeyQuery, parameters)
            null
        } catch (e: Exception) {
            e
        }

    private fun assertPositionReadFailure(expectedCause: Throwable, thrown: Throwable?) {
        Assertions.assertInstanceOf(SystemErrorException::class.java, thrown)
        Assertions.assertEquals(
            "The value of column 'v' could not be read. " +
                "This value is required to record the position of the read.",
            thrown!!.message,
        )
        Assertions.assertSame(expectedCause, thrown.cause)
    }

    private fun positionSnapshot(v: String?, k: Int?, vararg nulled: EmittedField) =
        QuerierRowSnapshot(
            mapOf("k" to k),
            nulled.associateWith { FieldValueChange.RETRIEVAL_FAILURE_TOTAL },
            mapOf("v" to v),
        )

    private fun snapshot(v: String?, k: Int, vararg nulled: EmittedField) =
        QuerierRowSnapshot(
            mapOf("v" to v, "k" to k),
            nulled.associateWith { FieldValueChange.RETRIEVAL_FAILURE_TOTAL },
        )

    /** Runs [q] with [faults] and adds each row to [rows] as soon as it is produced. */
    private fun readInto(
        rows: MutableList<QuerierRowSnapshot>,
        faults: ReadFaults,
        q: SelectQuery,
        parameters: SelectQuerier.Parameters = SelectQuerier.Parameters(),
    ) {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val config = H2SourceConfigurationFactory().make(configPojo)
        val connectionFactory =
            object : JdbcConnectionFactory(config) {
                override fun get(): Connection = wrapFaultyConnection(super.get(), faults)
            }
        JdbcSelectQuerier(connectionFactory).executeQuery(q, parameters).use { result ->
            for (row in result) {
                rows.add(
                    QuerierRowSnapshot(
                        row.data.mapValues { (_, value) -> value.fieldValue },
                        row.changes.toMap(),
                        row.nonEmittedData.mapValues { (_, value) -> value.fieldValue },
                    ),
                )
            }
        }
    }

    private fun runTest(
        q: SelectQuery,
        vararg expectedJson: String,
    ) {
        val configPojo: H2SourceConfigurationSpecification =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val config: H2SourceConfiguration = H2SourceConfigurationFactory().make(configPojo)
        val querier: SelectQuerier = JdbcSelectQuerier(JdbcConnectionFactory(config))
        // Vanilla query
        val expected: List<JsonNode> = expectedJson.map(Jsons::readTree)
        val actual: List<NativeRecordPayload> =
            querier.executeQuery(q).use { it.asSequence().toList().map { it.data } }
        val actualJson = actual.map { it.toJson() }.toList()
        Assertions.assertIterableEquals(expected, actualJson)
        // Query with reuseResultObject = true
        querier.executeQuery(q, SelectQuerier.Parameters(reuseResultObject = true)).use {
            var i = 0
            var previous: NativeRecordPayload? = null
            for (row in it) {
                if (i > 0) {
                    Assertions.assertTrue(previous === row.data)
                }
                Assertions.assertEquals(actual[i++].toJson(), row.data.toJson())
                previous = row.data
            }
        }
    }
}

private data class QuerierRowSnapshot(
    val data: Map<String, Any?>,
    val changes: Map<EmittedField, FieldValueChange>,
    val nonEmitted: Map<String, Any?> = emptyMap(),
)

private fun wrapTemporalTestConnection(connection: Connection): Connection =
    Proxy.newProxyInstance(
        Connection::class.java.classLoader,
        arrayOf(Connection::class.java),
    ) { _, method, args ->
        if (method.name == "prepareStatement") {
            wrapTemporalTestStatement(
                invokeDelegate(connection, method, args) as PreparedStatement,
            )
        } else {
            invokeDelegate(connection, method, args)
        }
    } as Connection

private fun wrapTemporalTestStatement(statement: PreparedStatement): PreparedStatement =
    Proxy.newProxyInstance(
        PreparedStatement::class.java.classLoader,
        arrayOf(PreparedStatement::class.java),
    ) { _, method, args ->
        if (method.name == "executeQuery" && args.isNullOrEmpty()) {
            wrapTemporalTestResultSet(invokeDelegate(statement, method, args) as ResultSet)
        } else {
            invokeDelegate(statement, method, args)
        }
    } as PreparedStatement

private fun wrapTemporalTestResultSet(resultSet: ResultSet): ResultSet =
    Proxy.newProxyInstance(
        ResultSet::class.java.classLoader,
        arrayOf(ResultSet::class.java),
    ) { _, method, args ->
        if (method.name in setOf("getDate", "getTimestamp") && args?.size == 1 && args[0] is Int) {
            when {
                resultSet.getString(args[0] as Int)?.startsWith("0001-01-01") == true -> null
                resultSet.getString(args[0] as Int)?.startsWith("0002-02-02") == true ->
                    throw SQLException(
                        "Value '2026-00-01' can not be represented as java.sql.Timestamp",
                    )
                else -> invokeDelegate(resultSet, method, args)
            }
        } else {
            invokeDelegate(resultSet, method, args)
        }
    } as ResultSet

/** Faults injected into the JDBC objects of a query by [wrapFaultyConnection]. */
private class ReadFaults(
    /** Called with the row number and the column index before a value is read. */
    var beforeGet: (row: Int, colIdx: Int) -> Unit = { _, _ -> },
) {
    enum class Handle {
        CONNECTION,
        STATEMENT,
        RESULT_SET,
    }

    /** The handle which reports that it is closed, if any. */
    var closed: Handle? = null

    /** When set, the result set cannot tell whether it is closed. */
    var resultSetIsClosedUnsupported = false
}

private fun wrapFaultyConnection(connection: Connection, faults: ReadFaults): Connection =
    Proxy.newProxyInstance(
        Connection::class.java.classLoader,
        arrayOf(Connection::class.java),
    ) { _, method, args ->
        when {
            method.name == "isClosed" && faults.closed == ReadFaults.Handle.CONNECTION -> true
            method.name == "prepareStatement" ->
                wrapFaultyStatement(
                    invokeDelegate(connection, method, args) as PreparedStatement,
                    faults,
                )
            else -> invokeDelegate(connection, method, args)
        }
    } as Connection

private fun wrapFaultyStatement(
    statement: PreparedStatement,
    faults: ReadFaults,
): PreparedStatement =
    Proxy.newProxyInstance(
        PreparedStatement::class.java.classLoader,
        arrayOf(PreparedStatement::class.java),
    ) { _, method, args ->
        when {
            method.name == "isClosed" && faults.closed == ReadFaults.Handle.STATEMENT -> true
            method.name == "executeQuery" && args.isNullOrEmpty() ->
                wrapFaultyResultSet(invokeDelegate(statement, method, args) as ResultSet, faults)
            else -> invokeDelegate(statement, method, args)
        }
    } as PreparedStatement

private fun wrapFaultyResultSet(resultSet: ResultSet, faults: ReadFaults): ResultSet =
    Proxy.newProxyInstance(
        ResultSet::class.java.classLoader,
        arrayOf(ResultSet::class.java),
    ) { _, method, args ->
        when {
            method.name == "isClosed" && faults.resultSetIsClosedUnsupported ->
                throw SQLFeatureNotSupportedException("isClosed")
            method.name == "isClosed" && faults.closed == ReadFaults.Handle.RESULT_SET -> true
            method.name in setOf("getInt", "getString") && args?.size == 1 && args[0] is Int -> {
                faults.beforeGet(resultSet.row, args[0] as Int)
                invokeDelegate(resultSet, method, args)
            }
            else -> invokeDelegate(resultSet, method, args)
        }
    } as ResultSet

private fun invokeDelegate(
    delegate: Any,
    method: Method,
    args: Array<out Any?>?,
): Any? =
    try {
        method.invoke(delegate, *(args ?: emptyArray()))
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }
