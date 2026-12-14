/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.IntegerValue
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
import io.airbyte.integrations.destination.postgres.sql.PostgresDirectLoadSqlGenerator
import io.airbyte.integrations.destination.postgres.write.load.PostgresInsertBuffer
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Isolated
import org.postgresql.ds.PGSimpleDataSource

/** Tests existing loader identity semantics, not activation of the encrypted writer. */
@Isolated
class EncryptedRowIdentityTest {
    @Test
    fun `COPY append table copy and dedup update keep raw ID paired with opaque ciphertext`() =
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
            val suffix = UUID.randomUUID().toString().replace("-", "")
            val target = TableName("public", "p3_target_$suffix")
            val staging = TableName("public", "p3_staging_$suffix")
            val copied = TableName("public", "p3_copied_$suffix")
            val mapping = linkedMapOf("id" to "id", "cursor" to "cursor", "email" to "email")
            // Explicit test-only BYTEA schema. The production schema rewrite is still P5/P6.
            val schema =
                ColumnSchema(
                    emptyMap(),
                    mapping,
                    linkedMapOf(
                        "id" to ColumnType("bigint", false),
                        "cursor" to ColumnType("bigint", false),
                        "email" to ColumnType("bytea", false),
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
                        StreamTableSchema(
                            TableNames(finalTableName = target),
                            schema,
                            Dedupe(primaryKey = listOf(listOf("id")), cursor = listOf("cursor")),
                        ),
                )
            val codec =
                StoredEncryptedFieldCodec(
                    ProfileRegistry(
                        profiles =
                            mapOf(
                                "gcp-v1" to
                                    EncryptionProfile(
                                        kmsKeyUri =
                                            "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
                                    ),
                            ),
                    ),
                )
            val header = EncryptionEnvelopeHeader("gcp-v1", "users-v1", "email-v1")
            fun context(rawId: String) =
                EncryptionContext("dataset-v1", "users-v1", "email-v1", rawId)
            val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
            fun crypt(mode: Int, bytes: ByteArray, rawId: String, nonce: Int): ByteArray {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    mode,
                    key,
                    GCMParameterSpec(128, ByteArray(12).also { it[11] = nonce.toByte() }),
                )
                cipher.updateAAD(codec.associatedData(header, context(rawId)))
                return cipher.doFinal(bytes)
            }
            val rawIds = List(3) { UUID.randomUUID().toString() }
            val payloads =
                List(3) { TypedFieldCodec().encode("synthetic-email-$it", LogicalType.STRING) }
            val envelopes =
                List(3) { index ->
                    codec.encode(
                        header,
                        crypt(Cipher.ENCRYPT_MODE, payloads[index], rawIds[index], index),
                        context(rawIds[index]),
                    )
                }
            suspend fun load(table: TableName, index: Int, id: Int, cursor: Int) {
                val buffer =
                    PostgresInsertBuffer(table, manager.getTableColumnNames(schema), client, config)
                buffer.accumulate(
                    mapOf(
                        "_airbyte_raw_id" to StringValue(rawIds[index]),
                        "_airbyte_extracted_at" to
                            TimestampWithTimezoneValue("2026-11-09T00:00:00Z"),
                        "_airbyte_meta" to ObjectValue(linkedMapOf()),
                        "_airbyte_generation_id" to IntegerValue(0.toBigInteger()),
                        "id" to IntegerValue(id.toBigInteger()),
                        "cursor" to IntegerValue(cursor.toBigInteger()),
                        "email" to
                            StringValue(
                                "\\x" + java.util.HexFormat.of().formatHex(envelopes[index]),
                            ),
                    ),
                )
                buffer.flush()
            }
            fun verify(table: TableName, expected: Map<Int, Int>) {
                dataSource.connection.use { connection ->
                    connection.createStatement().use { statement ->
                        statement
                            .executeQuery(
                                "SELECT id, _airbyte_raw_id, email FROM public.\"${table.name}\" ORDER BY id",
                            )
                            .use { rows ->
                                val actual = mutableSetOf<Int>()
                                while (rows.next()) {
                                    val id = rows.getInt(1)
                                    val index = expected.getValue(id)
                                    val rawId = rows.getString(2)
                                    assertEquals(rawIds[index], rawId)
                                    val stored = rows.getBytes(3)
                                    assertArrayEquals(envelopes[index], stored)
                                    val parsed = codec.decode(stored, context(rawId))
                                    assertArrayEquals(
                                        payloads[index],
                                        crypt(
                                            Cipher.DECRYPT_MODE,
                                            parsed.tinkCiphertext.toByteArray(),
                                            rawId,
                                            index,
                                        ),
                                    )
                                    if (index == 1) {
                                        assertThrows<AEADBadTagException> {
                                            crypt(
                                                Cipher.DECRYPT_MODE,
                                                parsed.tinkCiphertext.toByteArray(),
                                                rawIds[0],
                                                index,
                                            )
                                        }
                                    }
                                    actual += id
                                }
                                assertEquals(expected.keys, actual)
                            }
                    }
                }
            }
            try {
                listOf(target, staging, copied).forEach { table ->
                    val (ddl, indexes) = sql.createTable(stream, table, false)
                    dataSource.connection.use { connection ->
                        connection.createStatement().use {
                            it.execute(ddl)
                            it.execute(indexes)
                        }
                    }
                }
                load(target, 0, 1, 1)
                verify(target, mapOf(1 to 0))
                load(staging, 1, 1, 2)
                load(staging, 2, 2, 3)
                client.upsertTable(stream, ColumnNameMapping(mapping), staging, target)
                verify(target, mapOf(1 to 1, 2 to 2))
                client.copyTable(ColumnNameMapping(mapping), target, copied)
                verify(copied, mapOf(1 to 1, 2 to 2))
            } finally {
                listOf(copied, staging, target).forEach { client.dropTable(it) }
            }
        }
}
