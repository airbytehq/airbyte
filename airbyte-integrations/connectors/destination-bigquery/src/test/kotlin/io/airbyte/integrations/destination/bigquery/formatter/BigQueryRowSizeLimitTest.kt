/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.formatter

import io.airbyte.cdk.data.LeafAirbyteSchemaType
import io.airbyte.cdk.load.command.Append
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.data.FieldType
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.cdk.load.data.StringType
import io.airbyte.cdk.load.data.csv.toCsvHeader
import io.airbyte.cdk.load.data.withAirbyteMeta
import io.airbyte.cdk.load.file.csv.toCsvPrinterWithHeader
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
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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

    @ParameterizedTest
    @EnumSource(Format::class)
    fun `enforces encoded row size and preserves other fields`(format: Format) {
        val original = render(format, BIGQUERY_ROW_BUDGET_BYTES)
        assertEquals(original, render(format, original.bytes))

        val withoutSummary = render(format, original.bytes - 1)
        assertTrue(withoutSummary.bytes < original.bytes)
        assertEquals(listOf("summary"), withoutSummary.nulled)
        assertEquals(other, withoutSummary.other)

        val withoutBoth = render(format, withoutSummary.bytes - 8)
        assertTrue(withoutBoth.bytes <= withoutSummary.bytes - 8)
        assertEquals(setOf("summary", "other"), withoutBoth.nulled.toSet())
    }

    private fun render(format: Format, budget: Long): Rendered {
        val accessors = stream.airbyteValueProxyFieldAccessors
        return when (format) {
            Format.JSON_TO_NDJSON ->
                readJson(BigQueryRecordFormatter(mapping, false, budget).formatRecord(jsonRecord()))
            Format.PROTOBUF_TO_NDJSON ->
                readJson(
                    ProtoToBigQueryStandardInsertRecordFormatter(
                            accessors,
                            mapping,
                            stream,
                            rowBudgetBytes = budget,
                        )
                        .formatRecord(protoRecord()),
                )
            Format.JSON_TO_CSV ->
                readCsv(BigQueryCSVRowGenerator(budget).generate(jsonRecord(), csvSchema))
            Format.PROTOBUF_TO_CSV ->
                readCsv(
                    ProtoToBigQueryCSVRowGenerator(headers, stream, accessors, budget)
                        .generate(protoRecord())
                        .asList(),
                )
        }
    }

    private fun jsonRecord(): DestinationRecordRaw {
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

    private fun protoRecord(): DestinationRecordRaw {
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
        val output = ByteArrayOutputStream()
        csvSchema.toCsvPrinterWithHeader(output).use { printer ->
            printer.flush()
            output.reset()
            printer.printRecord(row)
        }
        val nulled =
            changedFields(Jsons.readTree(row[headers.indexOf(Meta.COLUMN_NAME_AB_META)] as String))
        assertEquals(tag, row[headers.indexOf("tag")])
        assertEquals(
            "summary" in nulled,
            row[headers.indexOf("summary")] == BigQueryConsts.NULL_MARKER,
        )
        return Rendered(output.size().toLong(), nulled, row[headers.indexOf("other")] as String)
    }

    private fun changedFields(meta: com.fasterxml.jackson.databind.JsonNode): List<String> =
        meta["changes"].map {
            assertEquals("NULLED", it["change"].asText())
            assertEquals("DESTINATION_RECORD_SIZE_LIMITATION", it["reason"].asText())
            it["field"].asText()
        }

    private data class Rendered(val bytes: Long, val nulled: List<String>, val other: String?)
}
