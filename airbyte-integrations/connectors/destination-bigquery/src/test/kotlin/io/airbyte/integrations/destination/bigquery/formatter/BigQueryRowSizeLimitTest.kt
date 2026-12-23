/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.formatter

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.data.LeafAirbyteSchemaType
import io.airbyte.cdk.load.command.Append
import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.data.FieldType
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.cdk.load.data.StringType
import io.airbyte.cdk.load.data.csv.toCsvHeader
import io.airbyte.cdk.load.data.withAirbyteMeta
import io.airbyte.cdk.load.message.DestinationRecordJsonSource
import io.airbyte.cdk.load.message.DestinationRecordProtobufSource
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.orchestration.db.ColumnNameMapping
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.cdk.protocol.AirbyteValueProtobufEncoder
import io.airbyte.integrations.destination.bigquery.BigQueryConsts
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigQueryCSVRowGenerator
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.ProtoToBigQueryCSVRowGenerator
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteRecordMessage
import io.airbyte.protocol.protobuf.AirbyteMessage as ProtoMessage
import io.airbyte.protocol.protobuf.AirbyteRecordMessage as ProtoRecord
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class BigQueryRowSizeLimitTest {
    enum class Format {
        JSON_TO_NDJSON,
        PROTOBUF_TO_NDJSON,
        JSON_TO_CSV,
        PROTOBUF_TO_CSV,
    }

    private val tag = "keep"
    private val other = "é".repeat(150)
    private val summary = Jsons.createObjectNode().put("detail", "🐱\"\\\n".repeat(100))
    private val schema =
        ObjectType(
            linkedMapOf(
                "other" to FieldType(StringType, true),
                "summary" to
                    FieldType(
                        ObjectType(linkedMapOf("detail" to FieldType(StringType, true))),
                        true,
                    ),
                "tag" to FieldType(StringType, true),
            ),
        )
    private val stream =
        DestinationStream(
            unmappedNamespace = "namespace",
            unmappedName = "name",
            importType = Append,
            schema = schema,
            generationId = 42,
            minimumGenerationId = 0,
            syncId = 42,
            namespaceMapper = NamespaceMapper(),
        )
    private val csvSchema = schema.withAirbyteMeta(true)
    private val headers = csvSchema.toCsvHeader()
    private val mapping =
        ColumnNameMapping(mapOf("other" to "other", "summary" to "renamed", "tag" to "tag"))
    private val rawId = UUID.fromString("129b0dc6-826a-4e86-a50f-33250cbf63c2")
    private val encoder = AirbyteValueProtobufEncoder()

    @Test
    fun `counter drops the buffer and keeps counting across split unicode characters`() {
        val counter = BigQueryRowSizeLimiter.Utf8CountingWriter(bufferLimit = 3)
        counter.write("abc")
        assertEquals("abc", counter.bufferedJson)
        val emoji = "🐱".toCharArray()
        counter.write(emoji, 0, 1)
        counter.write(emoji, 1, 1)
        counter.write("é")
        assertNull(counter.bufferedJson)
        assertEquals(9L, counter.size)
    }

    @ParameterizedTest
    @EnumSource(Format::class, names = ["JSON_TO_NDJSON", "PROTOBUF_TO_NDJSON"])
    fun `large escaped JSON fields are counted before the row is built`(format: Format) {
        summary.put("detail", "\"".repeat(80_000))
        val original = render(format, BIGQUERY_ROW_BUDGET_BYTES)
        assertTrue(original.bytes > 160_000)
        assertEquals(original, render(format, original.bytes))
        val limited = render(format, 100_000)
        assertEquals(listOf("summary"), limited.nulled)
        assertEquals(other, limited.other)
        assertTrue(limited.bytes <= 100_000)
    }

    @ParameterizedTest
    @EnumSource(Format::class)
    fun `enforces encoded row size and preserves other fields`(format: Format) {
        val original = render(format, BIGQUERY_ROW_BUDGET_BYTES)
        // for CSV, bytes is the raw size: the doubled quotes in summary don't count
        assertEquals(original, render(format, original.bytes))

        val withoutSummary = render(format, original.bytes - 1)
        assertTrue(withoutSummary.bytes < original.bytes)
        assertEquals(listOf("summary"), withoutSummary.nulled)
        assertEquals(other, withoutSummary.other)
        assertEquals(withoutSummary, render(format, withoutSummary.bytes))

        val withoutBoth = render(format, withoutSummary.bytes - 1)
        assertTrue(withoutBoth.bytes < withoutSummary.bytes)
        assertEquals(setOf("summary", "other"), withoutBoth.nulled.toSet())
        assertEquals(withoutBoth, render(format, withoutBoth.bytes))
        assertThrows<IllegalStateException> { render(format, withoutBoth.bytes - 1) }
    }

    @ParameterizedTest
    @EnumSource(Format::class)
    fun `dedupe nulls a smaller field instead of a large primary key`(format: Format) {
        // summary is the largest field, and its column name differs from its field name
        val dedupe = dedupeStream(primaryKey = "summary", cursor = "tag")
        val original = render(format, BIGQUERY_ROW_BUDGET_BYTES, dedupe)

        assertEquals(listOf("other"), render(format, original.bytes - 1, dedupe).nulled)
    }

    @ParameterizedTest
    @EnumSource(Format::class)
    fun `dedupe fails with a config error rather than null the primary key or cursor`(
        format: Format,
    ) {
        val withoutSummary = render(format, render(format, BIGQUERY_ROW_BUDGET_BYTES).bytes - 1)
        val budget = withoutSummary.bytes - 1

        for (dedupe in
            listOf(
                dedupeStream(primaryKey = "other", cursor = "tag"),
                dedupeStream(primaryKey = "tag", cursor = "other"),
            )) {
            assertEquals(withoutSummary, render(format, withoutSummary.bytes, dedupe))
            val error = assertThrows<ConfigErrorException> { render(format, budget, dedupe) }
            assertTrue(error.message!!.contains("namespace.name"))
            assertTrue(error.message!!.contains("other"))
        }
    }

    private fun dedupeStream(primaryKey: String, cursor: String) =
        stream.copy(
            importType = Dedupe(primaryKey = listOf(listOf(primaryKey)), cursor = listOf(cursor)),
        )

    private fun render(
        format: Format,
        budget: Long,
        stream: DestinationStream = this.stream,
    ): Rendered {
        val accessors = stream.airbyteValueProxyFieldAccessors
        return when (format) {
            Format.JSON_TO_NDJSON ->
                readJson(
                    BigQueryRecordFormatter(mapping, false, budget)
                        .formatRecord(jsonRecord(stream)),
                )
            Format.PROTOBUF_TO_NDJSON ->
                readJson(
                    ProtoToBigQueryStandardInsertRecordFormatter(
                            accessors,
                            mapping,
                            stream,
                            rowBudgetBytes = budget,
                        )
                        .formatRecord(protoRecord(stream)),
                )
            Format.JSON_TO_CSV ->
                readCsv(BigQueryCSVRowGenerator(budget).generate(jsonRecord(stream), csvSchema))
            Format.PROTOBUF_TO_CSV ->
                readCsv(
                    ProtoToBigQueryCSVRowGenerator(headers, stream, accessors, budget)
                        .generate(protoRecord(stream))
                        .asList(),
                )
        }
    }

    private fun jsonRecord(stream: DestinationStream): DestinationRecordRaw {
        val data = Jsons.createObjectNode().put("other", other).put("tag", tag)
        data.set<com.fasterxml.jackson.databind.JsonNode>("summary", summary)
        val message =
            AirbyteMessage().withRecord(AirbyteRecordMessage().withEmittedAt(1234).withData(data))
        return DestinationRecordRaw(
            stream,
            DestinationRecordJsonSource(message),
            0,
            airbyteRawId = rawId,
        )
    }

    private fun protoRecord(stream: DestinationStream): DestinationRecordRaw {
        val record =
            ProtoRecord.AirbyteRecordMessageProtobuf.newBuilder()
                .setEmittedAtMs(1234)
                .addData(encoder.encode(other, LeafAirbyteSchemaType.STRING))
                .addData(
                    encoder.encode(summary.toString().toByteArray(), LeafAirbyteSchemaType.JSONB),
                )
                .addData(encoder.encode(tag, LeafAirbyteSchemaType.STRING))
        val message = ProtoMessage.AirbyteMessageProtobuf.newBuilder().setRecord(record).build()
        return DestinationRecordRaw(
            stream,
            DestinationRecordProtobufSource(message),
            0,
            airbyteRawId = rawId,
        )
    }

    private fun readJson(row: String): Rendered {
        val data = Jsons.readTree(row)
        val nulled = changedFields(data[Meta.COLUMN_NAME_AB_META])
        assertEquals(tag, data["tag"].asText())
        assertEquals(
            "summary" in nulled,
            data.path("renamed").isMissingNode || data.path("renamed").isNull,
        )
        return Rendered(row.toByteArray().size.toLong() + 1, nulled, data["other"]?.textValue())
    }

    private fun readCsv(row: List<Any>): Rendered {
        val nulled =
            changedFields(Jsons.readTree(row[headers.indexOf(Meta.COLUMN_NAME_AB_META)] as String))
        assertEquals(tag, row[headers.indexOf("tag")])
        assertEquals(
            "summary" in nulled,
            row[headers.indexOf("summary")] == BigQueryConsts.NULL_MARKER,
        )
        val bytes = row.sumOf { it.toString().toByteArray().size.toLong() }
        return Rendered(bytes, nulled, row[headers.indexOf("other")] as String)
    }

    private fun changedFields(meta: com.fasterxml.jackson.databind.JsonNode): List<String> =
        meta["changes"].map {
            assertEquals("NULLED", it["change"].asText())
            assertEquals("DESTINATION_RECORD_SIZE_LIMITATION", it["reason"].asText())
            it["field"].asText()
        }

    private data class Rendered(val bytes: Long, val nulled: List<String>, val other: String?)
}
