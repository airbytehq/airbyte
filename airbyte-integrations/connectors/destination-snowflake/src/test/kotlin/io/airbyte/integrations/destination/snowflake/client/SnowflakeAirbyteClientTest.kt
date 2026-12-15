/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.client

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_EXTRACTED_AT
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_GENERATION_ID
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_LOADED_AT
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_META
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_RAW_ID
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.table.ColumnNameMapping
import io.airbyte.cdk.load.table.directload.DirectLoadInitialStatus
import io.airbyte.cdk.load.table.directload.DirectLoadTableDedupTruncateStreamLoader
import io.airbyte.cdk.load.table.directload.DirectLoadTableStatus
import io.airbyte.integrations.destination.snowflake.schema.SnowflakeColumnManager
import io.airbyte.integrations.destination.snowflake.schema.toSnowflakeCompatibleName
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfiguration
import io.airbyte.integrations.destination.snowflake.sql.QUOTE
import io.airbyte.integrations.destination.snowflake.sql.SnowflakeDataType
import io.airbyte.integrations.destination.snowflake.sql.SnowflakeDirectLoadSqlGenerator
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import io.mockk.verifyOrder
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource
import kotlinx.coroutines.runBlocking
import net.snowflake.client.api.exception.SnowflakeSQLException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class SnowflakeAirbyteClientTest {

    private lateinit var client: SnowflakeAirbyteClient
    private lateinit var dataSource: DataSource
    private lateinit var sqlGenerator: SnowflakeDirectLoadSqlGenerator
    private lateinit var snowflakeConfiguration: SnowflakeConfiguration
    private lateinit var columnManager: SnowflakeColumnManager

    @BeforeEach
    fun setup() {
        dataSource = mockk()
        sqlGenerator = mockk(relaxed = true)
        snowflakeConfiguration =
            mockk(relaxed = true) { every { database } returns "test_database" }
        columnManager = mockk(relaxed = true)
        client =
            SnowflakeAirbyteClient(
                dataSource,
                sqlGenerator,
                snowflakeConfiguration,
                columnManager,
                metaColumnRepairEnabled = false,
            )
    }

    private fun mockTableMetadata(
        vararg tables: Pair<String, Long>,
        ignoreCase: Boolean = false,
    ): PreparedStatement {
        var index = -1
        val metadata =
            mockk<ResultSet>(relaxed = true) {
                every { next() } answers { ++index < tables.size }
                every { getString("name") } answers { tables[index].first }
                every { getLong("rows") } answers { tables[index].second }
            }
        val query =
            mockk<PreparedStatement>(relaxed = true) { every { executeQuery() } returns metadata }
        val parameter =
            mockk<ResultSet>(relaxed = true) {
                every { next() } returns true andThen false
                every { getString("key") } returns "QUOTED_IDENTIFIERS_IGNORE_CASE"
                every { getBoolean("value") } returns ignoreCase
            }
        val statement =
            mockk<Statement>(relaxed = true) {
                every { executeQuery(match { it.contains("QUOTED_IDENTIFIERS_IGNORE_CASE") }) } returns
                    parameter
            }
        val connection =
            mockk<Connection>(relaxed = true) {
                every { prepareStatement(any()) } returns query
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns connection
        return query
    }

    @Test
    fun `wildcard matches must not hide a populated destination`() = runBlocking {
        mockTableMetadata("A-B" to 0L, "A_B" to 42L)
        assertEquals(42L, client.countTable(TableName("NS", "A_B")))
    }

    @Test
    fun `wildcard matches alone do not imply existence`() = runBlocking {
        mockTableMetadata("ABC" to 1L, "AXYC" to 2L)
        assertFalse(client.tableExists(TableName("NS", "A%C")))
    }

    @Test
    fun `quoted identifiers use the literal name and preserve case by default`() = runBlocking {
        val query = mockTableMetadata("A\"B" to 0L, "a\"b" to 7L)
        assertEquals(7L, client.countTable(TableName("NS", "a\"\"b")))
        verify { query.setString(1, "a\"b") }
    }

    @Test
    fun `case insensitive quoted identifiers resolve to the uppercase table`() = runBlocking {
        mockTableMetadata("MiXeD" to 0L, "MIXED" to 9L, ignoreCase = true)
        assertEquals(9L, client.countTable(TableName("NS", "MiXeD")))
    }

    @Test
    fun testCountTable() {
        val tableName = TableName(namespace = "namespace", name = "NAME")
        val resultSet =
            mockk<ResultSet> {
                every { next() } returns true andThen false
                every { getString("name") } returns tableName.name
                every { close() } just Runs
                every { getLong("rows") } returns 1L
            }
        val preparedStatement =
            mockk<PreparedStatement> {
                every { setString(any(), any()) } just runs
                every { executeQuery() } returns resultSet
                every { close() } just runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { prepareStatement(any()) } returns preparedStatement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val result = client.countTable(tableName)
            assertEquals(1L, result)
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testCountMissingTable() {
        val tableName = TableName(namespace = "namespace", name = "NAME")
        val resultSet =
            mockk<ResultSet> {
                every { next() } returns false
                every { close() } just Runs
            }
        val preparedStatement =
            mockk<PreparedStatement> {
                every { setString(any(), any()) } just runs
                every { executeQuery() } returns resultSet
                every { close() } just runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { prepareStatement(any()) } returns preparedStatement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val result = client.countTable(tableName)
            assertEquals(null, result)
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testCountEmptyTable() {
        val tableName = TableName(namespace = "namespace", name = "NAME")
        val resultSet =
            mockk<ResultSet> {
                every { next() } returns true andThen false
                every { getString("name") } returns tableName.name
                every { close() } just Runs
                every { getLong("rows") } returns 0L
            }
        val preparedStatement =
            mockk<PreparedStatement> {
                every { setString(any(), any()) } just runs
                every { executeQuery() } returns resultSet
                every { close() } just runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { prepareStatement(any()) } returns preparedStatement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val result = client.countTable(tableName)
            assertEquals(0L, result)
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testCreateNamespace() {
        val namespace = "namespace"

        // Mock for schema check - schema doesn't exist
        val schemaCheckResultSet =
            mockk<ResultSet> {
                every { next() } returns true
                every { getBoolean("SCHEMA_EXISTS") } returns false
                every { close() } just Runs
            }

        // Mock for other operations
        val createResultSet = mockk<ResultSet>(relaxed = true)

        val preparedStatement =
            mockk<PreparedStatement>(relaxed = true) {
                every { executeQuery() } returns schemaCheckResultSet
                every { close() } just Runs
            }

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns createResultSet
                every { close() } just Runs
            }

        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
                every { prepareStatement(any()) } returns preparedStatement
            }

        every { dataSource.connection } returns mockConnection
        runBlocking {
            client.createNamespace(namespace)
            verify(exactly = 1) { sqlGenerator.createNamespace(namespace) }
            verify(exactly = 1) { preparedStatement.close() }
            verify(exactly = 1) { statement.close() }
            verify(exactly = 2) { mockConnection.close() }
        }
    }

    @Test
    fun testCreateNamespaceWhenAlreadyExists() {
        val namespace = "namespace"

        // Mock for schema check - schema already exists
        val schemaCheckResultSet =
            mockk<ResultSet> {
                every { next() } returns true
                every { getBoolean("SCHEMA_EXISTS") } returns true
                every { close() } just Runs
            }

        val preparedStatement =
            mockk<PreparedStatement>(relaxed = true) {
                every { executeQuery() } returns schemaCheckResultSet
                every { close() } just Runs
            }

        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { prepareStatement(any()) } returns preparedStatement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.createNamespace(namespace)
            verify(exactly = 0) {
                sqlGenerator.createNamespace(namespace)
            } // Should NOT create schema
            verify(exactly = 1) { preparedStatement.close() }
            verify(exactly = 1) { mockConnection.close() } // Only 2 closes: check + format
        }
    }

    @Test
    fun testCreateTable() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val stream = mockk<DestinationStream>(relaxed = true)
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.createTable(
                stream = stream,
                tableName = tableName,
                columnNameMapping = columnNameMapping,
                replace = true,
            )
            verify(exactly = 1) { sqlGenerator.createTable(tableName, any(), true) }
            verify(exactly = 1) { sqlGenerator.createSnowflakeStage(tableName) }
            verify(exactly = 2) { mockConnection.close() }
        }
    }

    @Test
    fun `zero-record incremental dedup skips temp DDL merge and drop`() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val stream =
            mockk<DestinationStream>(relaxed = true) { every { minimumGenerationId } returns 0L }
        val tempTableName = TableName(namespace = "namespace", name = "temp")
        val realTableName = TableName(namespace = "namespace", name = "real")

        runBlocking {
            client.createTempTable(stream, tempTableName, columnNameMapping, replace = true)
            client.upsertTable(stream, columnNameMapping, tempTableName, realTableName)
            client.dropTable(tempTableName)
        }

        verify(exactly = 0) { sqlGenerator.createTable(any(), any(), any()) }
        verify(exactly = 0) { sqlGenerator.createSnowflakeStage(any()) }
        verify(exactly = 0) { sqlGenerator.upsertTable(any(), any(), any()) }
        verify(exactly = 0) { sqlGenerator.dropTable(any()) }
        verify(exactly = 0) { dataSource.connection }
    }

    @Test
    fun `empty dedup refresh drops the obsolete recovery table after overwrite`() {
        val stream =
            mockk<DestinationStream>(relaxed = true) {
                every { minimumGenerationId } returns 2L
                every { generationId } returns 2L
            }
        val real = TableName("NS", "REAL")
        val temp = TableName("NS", "TEMP")
        val replacement = TableName("NS", "REPLACEMENT")
        val existing = DirectLoadTableStatus(isEmpty = false)
        val generation =
            mockk<ResultSet>(relaxed = true) {
                every { next() } returns true
                every { getLong(any<String>()) } returns 1L
            }
        mockTableMetadata("REAL" to 5L)
        every { sqlGenerator.getGenerationId(any()) } returns "generation"
        val statement = dataSource.connection.createStatement()
        every { statement.executeQuery("generation") } returns generation
        every { sqlGenerator.dropTable(temp) } returns "drop obsolete temp"
        val loader =
            DirectLoadTableDedupTruncateStreamLoader(
                stream,
                DirectLoadInitialStatus(realTable = existing, tempTable = existing),
                real,
                temp,
                mockk<ColumnNameMapping>(relaxed = true),
                client,
                client,
                mockk(relaxed = true),
                { replacement },
            )

        runBlocking {
            loader.start()
            loader.teardown(completedSuccessfully = true)
        }

        verifyOrder {
            sqlGenerator.getGenerationId(temp)
            sqlGenerator.cloneTableWith(replacement, real)
            sqlGenerator.dropTable(replacement)
            sqlGenerator.dropTable(temp)
            statement.executeQuery("drop obsolete temp")
        }
        verify(exactly = 0) { sqlGenerator.upsertTable(any(), any(), any()) }
    }

    @Test
    fun `empty overwrite materializes source and replaces target`() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val stream = mockk<DestinationStream>(relaxed = true)
        val tempTableName = TableName(namespace = "namespace", name = "temp")
        val realTableName = TableName(namespace = "namespace", name = "REAL")
        val resultSet =
            mockk<ResultSet>(relaxed = true) {
                every { next() } returns true andThen false
                every { getString("name") } returns realTableName.name
                every { getLong("rows") } returns 1L
            }
        val preparedStatement =
            mockk<PreparedStatement>(relaxed = true) { every { executeQuery() } returns resultSet }
        val statement =
            mockk<Statement>(relaxed = true) { every { executeQuery(any()) } returns resultSet }
        val connection =
            mockk<Connection>(relaxed = true) {
                every { prepareStatement(any()) } returns preparedStatement
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns connection

        runBlocking {
            client.createTempTable(stream, tempTableName, columnNameMapping, replace = true)
            client.overwriteTable(tempTableName, realTableName)
        }

        verifyOrder {
            sqlGenerator.createTable(tempTableName, any(), true)
            sqlGenerator.createSnowflakeStage(tempTableName)
            sqlGenerator.cloneTableWith(tempTableName, realTableName)
            sqlGenerator.dropTable(tempTableName)
        }
    }

    @Test
    fun `concurrent puts wait for one complete table and stage initialization`() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val stream = mockk<DestinationStream>(relaxed = true)
        val tableName = TableName(namespace = "namespace", name = "temp")
        val createStarted = CountDownLatch(1)
        val allowCreateToFinish = CountDownLatch(1)
        val putAttempted = CountDownLatch(1)
        val stageReady = AtomicBoolean(false)
        val resultSet = mockk<ResultSet>(relaxed = true)

        every { sqlGenerator.createTable(tableName, any(), true) } returns "create-table"
        every { sqlGenerator.createSnowflakeStage(tableName) } returns "create-stage"
        every { sqlGenerator.putInStage(tableName, "/tmp/one.csv") } returns "put-one"
        every { sqlGenerator.putInStage(tableName, "/tmp/two.csv") } returns "put-two"

        val statement =
            mockk<Statement>(relaxed = true) {
                every { executeQuery(any()) } answers
                    {
                        when (firstArg<String>()) {
                            "create-table" -> {
                                createStarted.countDown()
                                assertTrue(allowCreateToFinish.await(5, TimeUnit.SECONDS))
                            }
                            "create-stage" -> stageReady.set(true)
                            "put-one",
                            "put-two" -> {
                                putAttempted.countDown()
                                assertTrue(
                                    stageReady.get(),
                                    "PUT executed before stage creation completed"
                                )
                            }
                        }
                        resultSet
                    }
            }
        val connection =
            mockk<Connection>(relaxed = true) { every { createStatement() } returns statement }
        every { dataSource.connection } returns connection

        runBlocking { client.createTempTable(stream, tableName, columnNameMapping, replace = true) }

        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit { client.putInStage(tableName, "/tmp/one.csv") }
            assertTrue(createStarted.await(5, TimeUnit.SECONDS))
            val second = executor.submit { client.putInStage(tableName, "/tmp/two.csv") }

            assertFalse(
                putAttempted.await(250, TimeUnit.MILLISECONDS),
                "A concurrent PUT ran while stage creation was still in progress",
            )
            allowCreateToFinish.countDown()
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
        } finally {
            allowCreateToFinish.countDown()
            executor.shutdownNow()
        }

        verify(exactly = 1) { sqlGenerator.createTable(tableName, any(), true) }
        verify(exactly = 1) { sqlGenerator.createSnowflakeStage(tableName) }
        verify(exactly = 1) { sqlGenerator.putInStage(tableName, "/tmp/one.csv") }
        verify(exactly = 1) { sqlGenerator.putInStage(tableName, "/tmp/two.csv") }
    }

    @Test
    fun `non-empty dedup materializes deferred merge target before upsert`() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val stream = mockk<DestinationStream>(relaxed = true)
        val sourceTableName = TableName(namespace = "namespace", name = "source")
        val targetTableName = TableName(namespace = "namespace", name = "target")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement>(relaxed = true) { every { executeQuery(any()) } returns resultSet }
        val connection =
            mockk<Connection>(relaxed = true) { every { createStatement() } returns statement }
        every { dataSource.connection } returns connection

        runBlocking {
            client.createTempTable(stream, sourceTableName, columnNameMapping, replace = true)
            client.putInStage(sourceTableName, "/tmp/data.csv")
            client.createTempTable(stream, targetTableName, columnNameMapping, replace = true)
            client.upsertTable(stream, columnNameMapping, sourceTableName, targetTableName)
        }

        verifyOrder {
            sqlGenerator.createTable(sourceTableName, any(), true)
            sqlGenerator.createSnowflakeStage(sourceTableName)
            sqlGenerator.putInStage(sourceTableName, "/tmp/data.csv")
            sqlGenerator.createTable(targetTableName, any(), true)
            sqlGenerator.createSnowflakeStage(targetTableName)
            sqlGenerator.upsertTable(any(), sourceTableName, targetTableName)
        }
    }

    @Test
    fun testCopyTable() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val sourceTableName = TableName(namespace = "namespace", name = "source")
        val destinationTableName = TableName(namespace = "namespace", name = "destination")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.copyTable(
                columnNameMapping = columnNameMapping,
                sourceTableName = sourceTableName,
                targetTableName = destinationTableName,
            )
            verify(exactly = 1) {
                sqlGenerator.copyTable(any<Set<String>>(), sourceTableName, destinationTableName)
            }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testUpsertTable() {
        val columnNameMapping = mockk<ColumnNameMapping>(relaxed = true)
        val sourceTableName = TableName(namespace = "namespace", name = "source")
        val destinationTableName = TableName(namespace = "namespace", name = "destination")
        val stream = mockk<DestinationStream>(relaxed = true)
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.upsertTable(
                stream = stream,
                columnNameMapping = columnNameMapping,
                sourceTableName = sourceTableName,
                targetTableName = destinationTableName,
            )
            verify(exactly = 1) {
                sqlGenerator.upsertTable(any(), sourceTableName, destinationTableName)
            }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testDropTable() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.dropTable(tableName)
            verify(exactly = 1) { sqlGenerator.dropTable(tableName) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testGetGenerationId() {
        val generationId = 2L
        val tableName = TableName(namespace = "namespace", name = "name")
        val generationIdColumnName = COLUMN_NAME_AB_GENERATION_ID.toSnowflakeCompatibleName()
        val resultSet =
            mockk<ResultSet> {
                every { next() } returns true
                every { getLong(generationIdColumnName) } returns generationId
            }
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection
        every { columnManager.getGenerationIdColumnName() } returns generationIdColumnName
        every { sqlGenerator.getGenerationId(tableName) } returns
            "SELECT $generationIdColumnName FROM ${tableName.toPrettyString(QUOTE)}"

        runBlocking {
            val result = client.getGenerationId(tableName)
            assertEquals(generationId, result)
            verify(exactly = 1) { sqlGenerator.getGenerationId(tableName) }
            verify(exactly = 1) { statement.close() }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testGetGenerationIdNoResult() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet> { every { next() } returns false }
        val statement = mockk<Statement> { every { executeQuery(any()) } returns resultSet }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val result = client.getGenerationId(tableName)
            assertEquals(0L, result)
            verify(exactly = 1) { sqlGenerator.getGenerationId(tableName) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testGetGenerationIdError() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet> { every { next() } throws SQLException("error") }
        val statement = mockk<Statement> { every { executeQuery(any()) } returns resultSet }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val result = client.getGenerationId(tableName)
            assertEquals(0L, result)
            verify(exactly = 1) { sqlGenerator.getGenerationId(tableName) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testCreateStaging() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.createSnowflakeStage(tableName)
            verify(exactly = 1) { sqlGenerator.createSnowflakeStage(tableName) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testPutInStaging() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val tempFilePath = "/some/file/path.csv"
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.putInStage(tableName, tempFilePath)
            verify(exactly = 1) { sqlGenerator.putInStage(tableName, tempFilePath) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testCopyFromStaging() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val resultSet = mockk<ResultSet>(relaxed = true)
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }

        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.copyFromStage(tableName, "test.csv.gz", listOf())
            verify(exactly = 1) { sqlGenerator.copyFromStage(tableName, "test.csv.gz", listOf()) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun testDescribeTable() {
        val tableName = TableName(namespace = "namespace", name = "name")
        val column1 = "column1"
        val column1Type = """{"type":"VARIANT","nullable":false}"""
        val column2 = "column2"
        val column2Type =
            """{"type":"TEXT","length":16777216,"byteLength":16777216,"nullable":false,"fixed":false}"""
        val resultSet =
            mockk<ResultSet> {
                every { next() } returns true andThen true andThen false
                every { getString(DESCRIBE_TABLE_COLUMN_NAME_FIELD) } returns
                    column1 andThen
                    column2
                every { getString(DESCRIBE_TABLE_COLUMN_TYPE_FIELD) } returns
                    column1Type andThen
                    column2Type
            }
        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        val expectedColumns = linkedMapOf(column1 to "VARIANT", column2 to "TEXT")

        every { dataSource.connection } returns mockConnection

        runBlocking {
            val columns = client.describeTable(tableName)
            assertEquals(expectedColumns, columns)
            verify(exactly = 1) { sqlGenerator.showColumns(tableName) }
            verify(exactly = 1) { mockConnection.close() }
        }
    }

    @Test
    fun `getColumnsFromDb should return correct column definitions`() {
        val tableName = TableName("test_namespace", "test_table")
        val resultSet = mockk<ResultSet>()
        every { resultSet.next() } returns true andThen true andThen true andThen false
        every { resultSet.getString("name") } returns
            "COL1" andThen
            COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName() andThen
            "COL2"
        every { resultSet.getString("type") } returns "VARCHAR(255)" andThen "NUMBER(38,0)"
        every { resultSet.getString("null?") } returns "Y" andThen "N" andThen "N"

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }

        val connection = mockk<Connection>()
        every { connection.createStatement() } returns statement
        every { connection.close() } just Runs

        every { dataSource.connection } returns connection

        // Mock the columnManager to return the correct set of meta columns
        every { columnManager.getMetaColumnNames() } returns
            setOf(COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName())

        val result = client.getColumnsFromDb(tableName)

        val expectedColumns =
            mapOf(
                "COL1" to ColumnType("VARCHAR", true),
                "COL2" to ColumnType("NUMBER", false),
            )

        assertEquals(expectedColumns, result)
    }

    @Test
    fun `getColumnsFromDb includes meta columns when the repair is enabled`() {
        val tableName = TableName("test_namespace", "test_table")
        val abRawId = COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName()
        val resultSet = mockk<ResultSet>()
        every { resultSet.next() } returns true andThen true andThen true andThen false
        every { resultSet.getString("name") } returns "COL1" andThen abRawId andThen "COL2"
        // With the repair enabled the meta row is no longer skipped, so its type is read too.
        every { resultSet.getString("type") } returns
            "VARCHAR(255)" andThen
            "TEXT" andThen
            "NUMBER(38,0)"
        every { resultSet.getString("null?") } returns "Y" andThen "N" andThen "N"

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns resultSet
                every { close() } just Runs
            }

        val connection = mockk<Connection>()
        every { connection.createStatement() } returns statement
        every { connection.close() } just Runs

        every { dataSource.connection } returns connection

        every { columnManager.getMetaColumnNames() } returns setOf(abRawId)

        val result = clientWithRepairEnabled().getColumnsFromDb(tableName)

        val expectedColumns =
            mapOf(
                "COL1" to ColumnType("VARCHAR", true),
                abRawId to ColumnType("TEXT", false),
                "COL2" to ColumnType("NUMBER", false),
            )

        assertEquals(expectedColumns, result)
    }

    @Test
    fun testCreateNamespaceWithNetworkFailure() {
        val namespace = "test_namespace"
        val sql = "CREATE SCHEMA test_namespace"

        every { sqlGenerator.createNamespace(namespace) } returns sql

        // Mock for schema check - should fail and throw exception
        val schemaCheckResultSet =
            mockk<ResultSet> {
                every { next() } returns true
                every { getBoolean("SCHEMA_EXISTS") } returns false
                every { close() } just Runs
            }

        val preparedStatement =
            mockk<PreparedStatement>(relaxed = true) {
                every { executeQuery() } returns schemaCheckResultSet
                every { close() } just Runs
            }

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } throws SQLException("Network error", "08S01")
                every { close() } just Runs
            }

        val connection =
            mockk<Connection> {
                every { createStatement() } returns statement
                every { prepareStatement(any()) } returns preparedStatement
                every { close() } just Runs
            }

        every { dataSource.connection } returns connection

        runBlocking {
            try {
                client.createNamespace(namespace)
                assert(false) { "Expected SQLException" }
            } catch (e: SQLException) {
                assertEquals("Network error", e.message)
                assertEquals("08S01", e.sqlState)
            }
            verify(exactly = 1) { preparedStatement.close() }
            verify(exactly = 1) { statement.close() }
            verify(exactly = 2) { connection.close() }
        }
    }

    @Test
    fun testCountTableWithClosedConnection() {
        val tableName = TableName("namespace", "table")
        val sql = "SELECT COUNT(*) FROM namespace.table"

        every { sqlGenerator.countTable(tableName) } returns sql

        val connection = mockk<Connection>()

        every { dataSource.connection } returns connection
        every { connection.isClosed } returns true
        every { connection.close() } just Runs

        runBlocking {
            try {
                client.countTable(tableName)
                assert(false) { "Expected error for closed connection" }
            } catch (_: Exception) {
                // Expected - connection was closed
            }
        }
    }

    @Test
    fun testExecuteWithTransientNetworkError() {
        val connection = mockk<Connection>()
        val statement = mockk<Statement>()
        val sql = "INSERT INTO table VALUES (1)"

        every { dataSource.connection } returns connection
        every { connection.createStatement() } returns statement
        every { statement.close() } just Runs

        // Simulate transient network error (typically retryable)
        every { statement.executeQuery(sql) } throws
            SnowflakeSQLException("Request reached its timeout", "HY000", 390114)
        every { statement.close() } just Runs
        every { connection.close() } just Runs

        try {
            client.execute(sql)
            assert(false) { "Expected SnowflakeSQLException" }
        } catch (e: SnowflakeSQLException) {
            assertEquals(390114, e.errorCode) // NETWORK_ERROR
            // In production, this would typically trigger a retry
        }
    }

    @Test
    fun testExecuteWithNoPrivilegesError() {
        val connection = mockk<Connection>()
        val statement = mockk<Statement>()
        val sql = "CREATE TABLE test_table (id INT)"

        every { dataSource.connection } returns connection
        every { connection.createStatement() } returns statement
        every { statement.close() } just Runs

        // Simulate permission error matching the user's case
        every { statement.executeQuery(sql) } throws
            SnowflakeSQLException(
                "SQL compilation error:\n" +
                    "Table 'APXT_REDLINING__CONTRACT_AGREEMENT__HISTORY' already exists, " +
                    "but current role has no privileges on it. " +
                    "If this is unexpected and you cannot resolve this problem, " +
                    "contact your system administrator. " +
                    "ACCOUNTADMIN role may be required to manage the privileges on the object.",
            )
        every { connection.close() } just Runs

        val exception = assertThrows<ConfigErrorException> { client.execute(sql) }

        // Verify the error message was wrapped as ConfigErrorException with original message
        assertTrue(exception.message!!.contains("current role has no privileges on it"))
        // Verify the cause is the original SnowflakeSQLException
        assertTrue(exception.cause is SnowflakeSQLException)
    }

    @Test
    fun testExecuteWithNonPermissionError() {
        val connection = mockk<Connection>()
        val statement = mockk<Statement>()
        val sql = "SELECT * FROM nonexistent_table"

        every { dataSource.connection } returns connection
        every { connection.createStatement() } returns statement
        every { statement.close() } just Runs

        // Simulate non-permission error (e.g., table not found)
        every { statement.executeQuery(sql) } throws
            SnowflakeSQLException("Table 'NONEXISTENT_TABLE' does not exist")
        every { connection.close() } just Runs

        // Non-permission errors should be thrown as-is, not wrapped
        val exception = assertThrows<SnowflakeSQLException> { client.execute(sql) }

        assertEquals("Table 'NONEXISTENT_TABLE' does not exist", exception.message)
    }

    @Test
    fun testCreateNamespaceWithPermissionError() {
        val namespace = "test_namespace"
        val sql = "CREATE SCHEMA test_namespace"

        every { sqlGenerator.createNamespace(namespace) } returns sql

        // Mock for schema check - returns false (schema doesn't exist)
        val schemaCheckResultSet =
            mockk<ResultSet> {
                every { next() } returns true
                every { getBoolean("SCHEMA_EXISTS") } returns false
                every { close() } just Runs
            }

        val preparedStatement =
            mockk<PreparedStatement>(relaxed = true) {
                every { executeQuery() } returns schemaCheckResultSet
                every { close() } just Runs
            }

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } throws
                    SnowflakeSQLException(
                        "Schema 'TEST_NAMESPACE' already exists, but current role has no privileges on it",
                    )
                every { close() } just Runs
            }

        val connection =
            mockk<Connection> {
                every { createStatement() } returns statement
                every { prepareStatement(any()) } returns preparedStatement
                every { close() } just Runs
            }

        every { dataSource.connection } returns connection

        runBlocking {
            val exception = assertThrows<ConfigErrorException> { client.createNamespace(namespace) }

            assertTrue(exception.message!!.contains("current role has no privileges on it"))
            assertTrue(exception.cause is SnowflakeSQLException)
        }
    }

    /** A DESCRIBE TABLE result set mapping column name -> raw type; every column nullable. */
    private fun mockDescribeTableResult(columns: Map<String, String>): ResultSet =
        mockk<ResultSet> {
            every { next() } returnsMany (List(columns.size) { true } + false)
            every { getString("name") } returnsMany columns.keys.toList()
            every { getString("type") } returnsMany columns.values.toList()
            every { getString("null?") } returns "Y"
        }

    /** The meta column repair is off by default; these tests opt in. */
    private fun clientWithRepairEnabled() =
        SnowflakeAirbyteClient(
            dataSource,
            sqlGenerator,
            snowflakeConfiguration,
            columnManager,
            metaColumnRepairEnabled = true,
        )

    @Test
    fun `ensureSchemaMatches adds missing meta columns when the repair is enabled`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns false
        val abRawId = COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName()
        val abExtractedAt = COLUMN_NAME_AB_EXTRACTED_AT.toSnowflakeCompatibleName()
        val abMeta = COLUMN_NAME_AB_META.toSnowflakeCompatibleName()
        val abGenerationId = COLUMN_NAME_AB_GENERATION_ID.toSnowflakeCompatibleName()

        // Pre-3.10.0-shaped table: only _AIRBYTE_RAW_ID and _AIRBYTE_EXTRACTED_AT. The single
        // DESCRIBE TABLE fetch (discoverSchema) serves both the meta column repair and the diff.
        val describeResultSet =
            mockDescribeTableResult(
                mapOf(
                    abRawId to "VARCHAR(16777216)",
                    abExtractedAt to "TIMESTAMP_TZ(9)",
                    "USER_COL" to "TEXT",
                ),
            )
        val statement =
            mockk<Statement> {
                // Stage creation, DESCRIBE TABLE, then the ALTERs.
                every { executeQuery(any()) } returns
                    mockk<ResultSet>() andThen
                    describeResultSet andThen
                    mockk<ResultSet>()
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        every { columnManager.getMetaColumns() } returns
            linkedMapOf(
                abRawId to ColumnType("VARCHAR", false),
                abExtractedAt to ColumnType("TIMESTAMP_TZ", false),
                abMeta to ColumnType("VARIANT", false),
                abGenerationId to ColumnType("NUMBER", true),
            )
        every { columnManager.getMetaColumnNames() } returns
            setOf(abRawId, abExtractedAt, abMeta, abGenerationId)

        val expectedMissing =
            mapOf(
                abMeta to ColumnType("VARIANT", false),
                abGenerationId to ColumnType("NUMBER", true),
            )
        val alterSql1 = """ALTER TABLE t ADD COLUMN IF NOT EXISTS "$abMeta" VARIANT;"""
        val alterSql2 = """ALTER TABLE t ADD COLUMN IF NOT EXISTS "$abGenerationId" NUMBER;"""
        every { sqlGenerator.addMetaColumns(tableName, expectedMissing) } returns
            setOf(alterSql1, alterSql2)

        runBlocking {
            clientWithRepairEnabled()
                .ensureSchemaMatches(
                    mockk<DestinationStream>(relaxed = true),
                    tableName,
                    ColumnNameMapping(emptyMap()),
                )
        }

        verify(exactly = 1) { sqlGenerator.addMetaColumns(tableName, expectedMissing) }
        verify(exactly = 1) { statement.executeQuery(alterSql1) }
        verify(exactly = 1) { statement.executeQuery(alterSql2) }
        // The repair reuses the schema diff's DESCRIBE TABLE fetch; no extra column query.
        verify(exactly = 1) { sqlGenerator.describeTable(any(), any()) }
        verify(exactly = 0) { sqlGenerator.showColumns(any()) }
    }

    @Test
    fun `ensureSchemaMatches does not repair a table that has all meta columns`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns false
        val abRawId = COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName()
        val abExtractedAt = COLUMN_NAME_AB_EXTRACTED_AT.toSnowflakeCompatibleName()
        val abMeta = COLUMN_NAME_AB_META.toSnowflakeCompatibleName()
        val abGenerationId = COLUMN_NAME_AB_GENERATION_ID.toSnowflakeCompatibleName()

        val describeResultSet =
            mockDescribeTableResult(
                mapOf(
                    abRawId to "VARCHAR(16777216)",
                    abExtractedAt to "TIMESTAMP_TZ(9)",
                    abMeta to "VARIANT",
                    abGenerationId to "NUMBER(38,0)",
                    "USER_COL" to "TEXT",
                ),
            )
        val statement =
            mockk<Statement> {
                // Stage creation, then DESCRIBE TABLE.
                every { executeQuery(any()) } returns mockk<ResultSet>() andThen describeResultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        every { columnManager.getMetaColumns() } returns
            linkedMapOf(
                abRawId to ColumnType("VARCHAR", false),
                abExtractedAt to ColumnType("TIMESTAMP_TZ", false),
                abMeta to ColumnType("VARIANT", false),
                abGenerationId to ColumnType("NUMBER", true),
            )
        every { columnManager.getMetaColumnNames() } returns
            setOf(abRawId, abExtractedAt, abMeta, abGenerationId)

        runBlocking {
            clientWithRepairEnabled()
                .ensureSchemaMatches(
                    mockk<DestinationStream>(relaxed = true),
                    tableName,
                    ColumnNameMapping(emptyMap()),
                )
        }

        verify(exactly = 0) { sqlGenerator.addMetaColumns(any(), any()) }
        verify(exactly = 1) { sqlGenerator.describeTable(any(), any()) }
        verify(exactly = 0) { sqlGenerator.showColumns(any()) }
    }

    @Test
    fun `ensureSchemaMatches compares meta column names case-insensitively`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns false
        val abRawId = COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName()
        val abExtractedAt = COLUMN_NAME_AB_EXTRACTED_AT.toSnowflakeCompatibleName()
        val abMeta = COLUMN_NAME_AB_META.toSnowflakeCompatibleName()
        val abGenerationId = COLUMN_NAME_AB_GENERATION_ID.toSnowflakeCompatibleName()

        // QUOTED_IDENTIFIERS_IGNORE_CASE scenario: stored names differ in case from expected.
        val describeResultSet =
            mockDescribeTableResult(
                mapOf(
                    abRawId.lowercase() to "VARCHAR(16777216)",
                    abExtractedAt.lowercase() to "TIMESTAMP_TZ(9)",
                    abMeta.lowercase() to "VARIANT",
                    abGenerationId.lowercase() to "NUMBER(38,0)",
                ),
            )
        val statement =
            mockk<Statement> {
                // Stage creation, then DESCRIBE TABLE.
                every { executeQuery(any()) } returns mockk<ResultSet>() andThen describeResultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        every { columnManager.getMetaColumns() } returns
            linkedMapOf(
                abRawId to ColumnType("VARCHAR", false),
                abExtractedAt to ColumnType("TIMESTAMP_TZ", false),
                abMeta to ColumnType("VARIANT", false),
                abGenerationId to ColumnType("NUMBER", true),
            )

        runBlocking {
            clientWithRepairEnabled()
                .ensureSchemaMatches(
                    mockk<DestinationStream>(relaxed = true),
                    tableName,
                    ColumnNameMapping(emptyMap()),
                )
        }

        verify(exactly = 0) { sqlGenerator.addMetaColumns(any(), any()) }
    }

    @Test
    fun `ensureSchemaMatches repairs meta columns in legacy raw mode`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns true

        // Pre-3.10.0-shaped raw table: missing
        // _airbyte_meta/_airbyte_generation_id/_airbyte_loaded_at.
        val describeResultSet =
            mockDescribeTableResult(
                mapOf(
                    COLUMN_NAME_AB_RAW_ID to "VARCHAR(16777216)",
                    COLUMN_NAME_AB_EXTRACTED_AT to "TIMESTAMP_TZ(9)",
                ),
            )
        val statement =
            mockk<Statement> {
                // First executeQuery is the stage creation, then DESCRIBE TABLE, then the ALTER.
                every { executeQuery(any()) } returns
                    mockk<ResultSet>() andThen
                    describeResultSet andThen
                    mockk<ResultSet>()
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        every { columnManager.getMetaColumns() } returns
            linkedMapOf(
                COLUMN_NAME_AB_RAW_ID to ColumnType("VARCHAR", false),
                COLUMN_NAME_AB_EXTRACTED_AT to ColumnType("TIMESTAMP_TZ", false),
                COLUMN_NAME_AB_META to ColumnType("VARIANT", false),
                COLUMN_NAME_AB_GENERATION_ID to ColumnType("NUMBER", true),
                COLUMN_NAME_AB_LOADED_AT to ColumnType("TIMESTAMP_TZ", true),
            )

        val expectedMissing =
            mapOf(
                COLUMN_NAME_AB_META to ColumnType("VARIANT", false),
                COLUMN_NAME_AB_GENERATION_ID to ColumnType("NUMBER", true),
                COLUMN_NAME_AB_LOADED_AT to ColumnType("TIMESTAMP_TZ", true),
            )
        val alterSql = "ALTER RAW TABLE"
        every { sqlGenerator.addMetaColumns(tableName, expectedMissing) } returns setOf(alterSql)

        runBlocking {
            clientWithRepairEnabled()
                .ensureSchemaMatches(
                    mockk<DestinationStream>(),
                    tableName,
                    ColumnNameMapping(emptyMap()),
                )
        }

        verify(exactly = 1) { sqlGenerator.createSnowflakeStage(tableName) }
        verify(exactly = 1) { sqlGenerator.addMetaColumns(tableName, expectedMissing) }
        verify(exactly = 1) { statement.executeQuery(alterSql) }
        // Only the repair's column fetch runs in raw mode; the schema diff must not.
        verify(exactly = 1) { sqlGenerator.describeTable(any(), any()) }
        verify(exactly = 0) { sqlGenerator.alterTable(any(), any(), any()) }
    }

    @Test
    fun `ensureSchemaMatches skips the meta column repair by default`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns false

        // Pre-3.10.0-shaped table, but the repair is not enabled.
        val describeResultSet =
            mockDescribeTableResult(
                mapOf(
                    COLUMN_NAME_AB_RAW_ID.toSnowflakeCompatibleName() to "VARCHAR(16777216)",
                    COLUMN_NAME_AB_EXTRACTED_AT.toSnowflakeCompatibleName() to "TIMESTAMP_TZ(9)",
                ),
            )
        val statement =
            mockk<Statement> {
                // Stage creation, then DESCRIBE TABLE (diff discovery only).
                every { executeQuery(any()) } returns mockk<ResultSet>() andThen describeResultSet
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        runBlocking {
            // The setup's client is constructed without opting into the repair.
            client.ensureSchemaMatches(
                mockk<DestinationStream>(relaxed = true),
                tableName,
                ColumnNameMapping(emptyMap()),
            )
        }

        verify(exactly = 0) { sqlGenerator.addMetaColumns(any(), any()) }
        verify(exactly = 0) { columnManager.getMetaColumns() }
        // The regular schema diff discovery still runs.
        verify(exactly = 1) { sqlGenerator.describeTable(any(), any()) }
    }

    @Test
    fun `ensureSchemaMatches in raw mode only creates the stage by default`() {
        val tableName = TableName("test_namespace", "test_table")
        every { snowflakeConfiguration.legacyRawTablesOnly } returns true

        val statement =
            mockk<Statement> {
                every { executeQuery(any()) } returns mockk<ResultSet>()
                every { close() } just Runs
            }
        val mockConnection =
            mockk<Connection> {
                every { close() } just Runs
                every { createStatement() } returns statement
            }
        every { dataSource.connection } returns mockConnection

        runBlocking {
            client.ensureSchemaMatches(
                mockk<DestinationStream>(),
                tableName,
                ColumnNameMapping(emptyMap()),
            )
        }

        verify(exactly = 1) { sqlGenerator.createSnowflakeStage(tableName) }
        verify(exactly = 0) { sqlGenerator.addMetaColumns(any(), any()) }
        verify(exactly = 0) { sqlGenerator.describeTable(any(), any()) }
        verify(exactly = 1) { statement.executeQuery(any()) }
    }

    @Test
    fun testToCanonicalDataTypeStripsArgumentsFromNonNumericTypes() {
        assertEquals("VARCHAR", toCanonicalDataType("VARCHAR(16777216)"))
        assertEquals("TIMESTAMP_TZ", toCanonicalDataType("TIMESTAMP_TZ(9)"))
        assertEquals("FLOAT", toCanonicalDataType("FLOAT"))
    }

    @Test
    fun testToCanonicalDataTypeMapsScaleZeroNumberToIntegerType() {
        // Integer columns are created as NUMBER and reported by DESCRIBE TABLE as NUMBER(38,0).
        assertEquals(SnowflakeDataType.NUMBER.typeName, toCanonicalDataType("NUMBER(38,0)"))
    }

    @Test
    fun testToCanonicalDataTypeThrowsWhenScaleIsAbsent() {
        // Bare NUMBER or NUMBER(precision) without explicit scale should throw
        assertThrows<IllegalArgumentException> { toCanonicalDataType("NUMBER") }
        assertThrows<IllegalArgumentException> { toCanonicalDataType("NUMBER(38)") }
    }

    @Test
    fun testToCanonicalDataTypeMapsPositiveScaleNumberToDecimalType() {
        // NUMBER, NUMERIC and DECIMAL are all synonyms.
        assertEquals(SnowflakeDataType.NUMERIC_38_9.typeName, toCanonicalDataType("NUMBER(38,9)"))
        assertEquals(SnowflakeDataType.NUMERIC_38_9.typeName, toCanonicalDataType("NUMERIC(38,9)"))
        assertEquals(SnowflakeDataType.NUMERIC_38_9.typeName, toCanonicalDataType("DECIMAL(38,9)"))
        assertEquals(SnowflakeDataType.NUMERIC_38_9.typeName, toCanonicalDataType("NUMBER(38, 9)"))
    }
}
