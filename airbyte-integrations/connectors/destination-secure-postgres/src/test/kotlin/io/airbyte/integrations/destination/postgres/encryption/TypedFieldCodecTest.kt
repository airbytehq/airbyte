/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.protobuf.ByteString
import io.airbyte.integrations.destination.postgres.encryption.proto.EncryptedFieldValue
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class TypedFieldCodecTest {
    private val codec = TypedFieldCodec()
    private val mapper = ObjectMapper()

    @Test
    fun `decode Python fixtures and emit independently encoded Kotlin vectors`() {
        val resource = javaClass.getResourceAsStream("/encryption/golden-v1.json")!!
        val vectors = mapper.readTree(resource)
        val outputs = mutableListOf<Map<String, String>>()
        vectors.forEach { vector ->
            val name = vector["name"].asText()
            val type = LogicalType.entries.single { it.wireName == vector["type"].asText() }
            val source = vector["value"]
            val value: Any? =
                if (source.isNull) null
                else
                    when (type) {
                        LogicalType.INTEGER -> BigInteger(source.asText())
                        LogicalType.DECIMAL -> BigDecimal(source.asText())
                        LogicalType.BOOLEAN -> source.booleanValue()
                        LogicalType.BINARY -> Base64.getDecoder().decode(source.asText())
                        else -> source.asText()
                    }
            val pythonBytes = Base64.getDecoder().decode(vector["protobuf_base64"].asText())
            val kotlinBytes = codec.encode(value, type)
            assertArrayEquals(pythonBytes, kotlinBytes, name)
            val decoded = codec.decode(pythonBytes, type)
            assertArrayEquals(kotlinBytes, codec.encode(decoded.value, type), name)
            if (source.isNull) assertNull(decoded.value) else assertEquals(type, decoded.type, name)
            outputs.add(
                mapOf(
                    "name" to name,
                    "protobuf_base64" to Base64.getEncoder().encodeToString(kotlinBytes),
                ),
            )
        }
        val directory = Path.of("build/codec")
        Files.createDirectories(directory)
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(directory.resolve("kotlin-vectors.json").toFile(), outputs)
    }

    @Test
    fun `JSON retains nested types precision scale and NUL`() {
        val json =
            codec.parseJson(
                """{"age":35,"code":"35","active":false,"nil":null,"nested":[{"n":12345678901234567890.1234567890}],"nul":"\u0000"}"""
                    .toByteArray(),
            )
        val result =
            codec.decode(codec.encode(json, LogicalType.JSON)).value
                as com.fasterxml.jackson.databind.JsonNode
        assertTrue(result["age"].isIntegralNumber)
        assertTrue(result["code"].isTextual)
        assertFalse(result["active"].booleanValue())
        assertTrue(result["nil"].isNull)
        assertEquals(
            BigDecimal("12345678901234567890.1234567890"),
            result["nested"][0]["n"].decimalValue(),
        )
        assertEquals("\u0000", result["nul"].asText())
    }

    @Test
    fun `does not infer types or accept lossy floating point`() {
        assertThrows<PayloadCodecException> { codec.encode("35", LogicalType.INTEGER) }
        assertThrows<PayloadCodecException> { codec.encode(35, LogicalType.STRING) }
        assertThrows<PayloadCodecException> { codec.encode(1.25, LogicalType.DECIMAL) }
        assertThrows<PayloadCodecException> {
            codec.encode(mapper.readTree("{\"n\":1.25}"), LogicalType.JSON)
        }
        assertEquals(
            "2026-11-09",
            codec.decode(codec.encode("2026-11-09", LogicalType.STRING)).value,
        )
        assertThrows<PayloadCodecException> {
            codec.decode(codec.encode(35, LogicalType.INTEGER), LogicalType.STRING)
        }
    }

    @Test
    fun `reject corrupt future ambiguous and oversized payloads without leaking contents`() {
        val invalid =
            listOf(
                byteArrayOf(),
                byteArrayOf(0xff.toByte()),
                EncryptedFieldValue.newBuilder()
                    .setFormatVersion(2)
                    .setStringValue("PRIVATE-CANARY")
                    .build()
                    .toByteArray(),
                EncryptedFieldValue.newBuilder().setFormatVersion(1).build().toByteArray(),
                EncryptedFieldValue.newBuilder()
                    .setFormatVersion(1)
                    .setNullValueValue(1)
                    .build()
                    .toByteArray(),
                codec.encode("PRIVATE-CANARY", LogicalType.STRING) +
                    byteArrayOf(0x80.toByte(), 1, 1),
                EncryptedFieldValue.newBuilder()
                    .setFormatVersion(1)
                    .setJsonValue(ByteString.copyFrom(byteArrayOf(0xff.toByte())))
                    .build()
                    .toByteArray(),
                EncryptedFieldValue.newBuilder()
                    .setFormatVersion(1)
                    .setJsonValue(ByteString.copyFromUtf8("{\"x\":1,\"x\":2}"))
                    .build()
                    .toByteArray(),
                EncryptedFieldValue.newBuilder()
                    .setFormatVersion(1)
                    .setDecimalValue("NaN")
                    .build()
                    .toByteArray(),
            )
        invalid.forEach { bytes ->
            val error = assertThrows<PayloadCodecException> { codec.decode(bytes) }
            assertEquals("Invalid or unsupported typed payload", error.message)
            assertNull(error.cause)
        }
        assertThrows<PayloadCodecException> {
            TypedFieldCodec(4).encode("too long", LogicalType.STRING)
        }
        assertThrows<PayloadCodecException> { codec.encode("\uD800", LogicalType.STRING) }
    }

    @Test
    fun `temporal contract rejects precision loss timezone confusion and invalid calendar values`() {
        listOf(
                "2026-11-09T12:30:00.123456789+07:00" to LogicalType.TIMESTAMP_TZ,
                "2026-11-09T12:30:00" to LogicalType.TIMESTAMP_TZ,
                "2026-11-09T12:30:00+07:00" to LogicalType.TIMESTAMP_LOCAL,
                "12:30:00.123456789" to LogicalType.TIME_LOCAL,
                "2026-02-30" to LogicalType.DATE,
                "+10000-01-01" to LogicalType.DATE,
            )
            .forEach { (value, type) ->
                assertThrows<PayloadCodecException> { codec.encode(value, type) }
            }
    }
}
