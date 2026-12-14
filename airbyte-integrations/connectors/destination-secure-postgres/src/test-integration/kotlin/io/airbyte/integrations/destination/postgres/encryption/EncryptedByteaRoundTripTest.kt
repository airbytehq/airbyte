/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.command.Append
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.IntegerValue
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.ObjectValue
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.data.TimestampWithTimezoneValue
import io.airbyte.cdk.load.schema.model.ColumnSchema
import io.airbyte.cdk.load.schema.model.StreamTableSchema
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.schema.model.TableNames
import io.airbyte.cdk.load.table.ColumnNameMapping
import io.airbyte.integrations.destination.postgres.PostgresContainerHelper
import io.airbyte.integrations.destination.postgres.client.PostgresAirbyteClient
import io.airbyte.integrations.destination.postgres.schema.PostgresColumnManager
import io.airbyte.integrations.destination.postgres.spec.CdcDeletionMode
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import io.airbyte.integrations.destination.postgres.sql.PostgresDataType
import io.airbyte.integrations.destination.postgres.sql.PostgresDirectLoadSqlGenerator
import io.airbyte.integrations.destination.postgres.write.load.PostgresInsertBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Isolated
import org.postgresql.ds.PGSimpleDataSource
import org.postgresql.util.PSQLException

@Isolated
class EncryptedByteaRoundTripTest {
    @Test
    fun `BYTEA preserves all byte values null and real Tink envelopes through formatter CSV and COPY`() =
        runTest {
            PostgresContainerHelper.start()
            val config =
                PostgresConfiguration(
                    host = PostgresContainerHelper.getHost(),
                    port = PostgresContainerHelper.getPort(),
                    database = PostgresContainerHelper.getDatabaseName(),
                    schema = "public",
                    username = PostgresContainerHelper.getUsername(),
                    password = PostgresContainerHelper.getPassword(),
                    ssl = false,
                    sslMode = null,
                    jdbcUrlParams = null,
                    cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
                    legacyRawTablesOnly = false,
                    internalTableSchema = null,
                    dropCascade = false,
                    unconstrainedNumber = false,
                    tunnelMethod = null,
                )
            val dataSource =
                PGSimpleDataSource().apply {
                    setURL("jdbc:postgresql://${config.host}:${config.port}/${config.database}")
                    user = config.username
                    password = config.password
                }
            val manager = PostgresColumnManager(config)
            val sql = PostgresDirectLoadSqlGenerator(manager, config)
            val client = PostgresAirbyteClient(dataSource, sql, manager, config, false)
            val table = TableName("public", "p5_" + UUID.randomUUID().toString().replace("-", ""))
            val mapping = linkedMapOf("name" to "name", "email" to "email")
            val schema =
                ColumnSchema(
                    emptyMap(),
                    mapping,
                    linkedMapOf(
                        "name" to ColumnType("varchar", false),
                        "email" to ColumnType(PostgresDataType.BYTEA.typeName, true),
                    ),
                )
            val stream =
                DestinationStream(
                    unmappedNamespace = "public",
                    unmappedName = "users",
                    generationId = 0,
                    minimumGenerationId = 0,
                    syncId = 1,
                    namespaceMapper = NamespaceMapper(),
                    tableSchema =
                        StreamTableSchema(TableNames(finalTableName = table), schema, Append),
                )
            val mapper = ObjectMapper()
            val fixtures =
                mapper.readTree(javaClass.getResourceAsStream("/encryption/tink-local-v1.json"))
            val expected = linkedMapOf<String, ByteArray?>()
            fun record(
                name: String,
                value: AirbyteValue,
                rawId: String = UUID.randomUUID().toString(),
            ) =
                mapOf(
                    "_airbyte_raw_id" to StringValue(rawId),
                    "_airbyte_extracted_at" to TimestampWithTimezoneValue("2026-11-09T00:00:00Z"),
                    "_airbyte_meta" to ObjectValue(linkedMapOf()),
                    "_airbyte_generation_id" to IntegerValue(0.toBigInteger()),
                    "name" to StringValue(name),
                    "email" to value,
                )
            try {
                val (ddl, indexes) = sql.createTable(stream, table, false)
                dataSource.connection.use { connection ->
                    connection.createStatement().use {
                        it.execute(ddl)
                        it.execute(indexes)
                    }
                }
                val buffer =
                    PostgresInsertBuffer(
                        table,
                        manager.getTableColumnNames(schema),
                        client,
                        config,
                        1,
                    )
                try {
                    fixtures["vectors"].forEach { vector ->
                        val name = vector["name"].asText()
                        val bytes = Base64.getDecoder().decode(vector["envelope_base64"].asText())
                        expected[name] = bytes
                        buffer.accumulate(
                            record(
                                name,
                                EncryptedBytea.toCsvValue(bytes),
                                vector["context"]["raw_id"].asText(),
                            ),
                        )
                    }
                    // Additional storage-only probes exercise each byte and a long value, not fake
                    // encrypted data.
                    listOf(
                            "all-bytes" to ByteArray(256) { it.toByte() },
                            "long-bytes" to ByteArray(1024 * 1024) { it.toByte() },
                        )
                        .forEach { (name, bytes) ->
                            expected[name] = bytes
                            buffer.accumulate(record(name, EncryptedBytea.toCsvValue(bytes)))
                        }
                    expected["sql-null"] = null
                    buffer.accumulate(record("sql-null", NullValue))
                    val path = buffer.csvFilePath!!
                    val csv = Files.readString(path)
                    listOf("alice@example.test", "0912345678", "12345678901234567890.1234567890")
                        .forEach { assertFalse(csv.contains(it)) }
                    assertEquals(
                        PosixFilePermissions.fromString("rw-------"),
                        Files.getPosixFilePermissions(path),
                    )
                    buffer.flush()
                    assertFalse(Files.exists(path))
                } finally {
                    buffer.close()
                }
                val actual = mutableMapOf<String, ByteArray?>()
                dataSource.connection.use { connection ->
                    connection.createStatement().use { statement ->
                        statement
                            .executeQuery("SELECT name, email FROM public.\"${table.name}\"")
                            .use { rows ->
                                while (rows.next()) actual[rows.getString(1)] = rows.getBytes(2)
                            }
                    }
                }
                assertEquals(expected.keys, actual.keys)
                expected.forEach { (name, bytes) ->
                    if (bytes == null) assertNull(actual[name])
                    else assertArrayEquals(bytes, actual[name], name)
                }
                val discovered = client.discoverSchema(table)
                assertEquals(
                    PostgresDataType.BYTEA.typeName,
                    discovered.columns.getValue("email").type,
                )
                repeat(2) { client.ensureSchemaMatches(stream, table, ColumnNameMapping(mapping)) }
                val cleartextSchema =
                    schema.copy(
                        finalSchema = schema.finalSchema + ("email" to ColumnType("varchar", true)),
                    )
                val cleartextStream =
                    stream.copy(
                        tableSchema = stream.tableSchema.copy(columnSchema = cleartextSchema),
                    )
                assertThrows<ConfigErrorException> {
                    client.ensureSchemaMatches(cleartextStream, table, ColumnNameMapping(mapping))
                }
                assertEquals("bytea", client.discoverSchema(table).columns.getValue("email").type)
                val outputs =
                    fixtures["vectors"].map { vector ->
                        mapOf(
                            "name" to vector["name"].asText(),
                            "type" to vector["type"].asText(),
                            "context" to vector["context"],
                            "encrypted_keyset_base64" to vector["encrypted_keyset_base64"].asText(),
                            "envelope_base64" to
                                Base64.getEncoder()
                                    .encodeToString(actual.getValue(vector["name"].asText())!!),
                        )
                    }
                Files.createDirectories(Path.of("build/codec"))
                mapper
                    .writerWithDefaultPrettyPrinter()
                    .writeValue(Path.of("build/codec/postgres-tink-vectors.json").toFile(), outputs)
                val failed =
                    PostgresInsertBuffer(
                        table,
                        manager.getTableColumnNames(schema),
                        client,
                        config,
                        1,
                    )
                failed.accumulate(record("bad-hex", StringValue("\\xINVALID")))
                val failedPath = failed.csvFilePath!!
                assertThrows<PSQLException> { failed.flush() }
                assertFalse(Files.exists(failedPath))
                assertEquals(33L, client.countTable(table))
            } finally {
                client.dropTable(table)
            }
        }
}
