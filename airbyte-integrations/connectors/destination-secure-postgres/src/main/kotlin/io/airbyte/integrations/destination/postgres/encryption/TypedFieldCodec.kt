/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.google.protobuf.ByteString
import com.google.protobuf.NullValue
import io.airbyte.integrations.destination.postgres.encryption.proto.EncryptedFieldValue
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField

class PayloadCodecException(message: String) : IllegalArgumentException(message)

data class DecodedField(val type: LogicalType?, val value: Any?)

/** Lossless for the declared logical domain, not an inference engine for arbitrary strings. */
class TypedFieldCodec(private val maxPayloadBytes: Int = 16 * 1024 * 1024) {
    private val mapper =
        ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)

    init {
        require(maxPayloadBytes > 0)
    }

    fun encode(value: Any?, type: LogicalType): ByteArray = safely {
        val builder = EncryptedFieldValue.newBuilder().setFormatVersion(1)
        if (value == null || value is JsonNode && value.isNull) {
            builder.nullValue = NullValue.NULL_VALUE
        } else
            when (type) {
                LogicalType.STRING -> builder.stringValue = text(value)
                LogicalType.BOOLEAN ->
                    builder.booleanValue =
                        when (value) {
                            is Boolean -> value
                            is JsonNode -> if (value.isBoolean) value.booleanValue() else invalid()
                            else -> invalid()
                        }
                LogicalType.INTEGER -> {
                    val integer =
                        when (value) {
                            is BigInteger -> value
                            is Byte,
                            is Short,
                            is Int,
                            is Long -> BigInteger(value.toString())
                            is JsonNode ->
                                if (value.isIntegralNumber) value.bigIntegerValue() else invalid()
                            else -> invalid()
                        }
                    if (integer.abs().toString().length > 4096) invalid()
                    when {
                        integer >= INT_MIN && integer <= INT_MAX ->
                            builder.intValue = integer.toInt()
                        integer >= LONG_MIN && integer <= LONG_MAX ->
                            builder.longValue = integer.toLong()
                        else -> builder.bigIntegerValue = integer.toString()
                    }
                }
                LogicalType.DECIMAL ->
                    builder.decimalValue =
                        when (value) {
                            is BigDecimal -> value.toString()
                            is JsonNode ->
                                if (
                                    value.isNumber && !value.isFloatingPointNumber ||
                                        value.isBigDecimal
                                )
                                    value.decimalValue().toString()
                                else invalid()
                            else -> invalid() // No Double/Float: precision could already have been
                        // lost.
                        }
                LogicalType.JSON -> {
                    val node =
                        when (value) {
                            is JsonNode -> value
                            is String -> parseJson(value.toByteArray(Charsets.UTF_8))
                            else -> invalid()
                        }
                    if (!node.isObject && !node.isArray) invalid()
                    validateJsonNumbers(node)
                    builder.jsonValue = ByteString.copyFrom(mapper.writeValueAsBytes(node))
                }
                LogicalType.BINARY ->
                    builder.binaryValue = ByteString.copyFrom(value as? ByteArray ?: invalid())
                LogicalType.DATE -> builder.dateValue = date(textOrTemporal(value)).toString()
                LogicalType.TIMESTAMP_TZ ->
                    builder.timestampValue =
                        offsetTimestamp(textOrTemporal(value)).format(OFFSET_TIMESTAMP)
                LogicalType.TIMESTAMP_LOCAL ->
                    builder.localTimestampValue =
                        localTimestamp(textOrTemporal(value)).format(LOCAL_TIMESTAMP)
                LogicalType.TIME_TZ ->
                    builder.offsetTimeValue = offsetTime(textOrTemporal(value)).format(OFFSET_TIME)
                LogicalType.TIME_LOCAL ->
                    builder.timeValue = localTime(textOrTemporal(value)).format(LOCAL_TIME)
            }
        builder.build().toByteArray().also { if (it.size > maxPayloadBytes) invalid() }
    }

    fun decode(bytes: ByteArray, expectedType: LogicalType? = null): DecodedField = safely {
        if (bytes.isEmpty() || bytes.size > maxPayloadBytes) invalid()
        val message = EncryptedFieldValue.parseFrom(bytes)
        if (message.formatVersion != 1 || message.unknownFields.asMap().isNotEmpty()) invalid()
        val result =
            when (message.dataCase) {
                EncryptedFieldValue.DataCase.STRING_VALUE ->
                    DecodedField(LogicalType.STRING, message.stringValue)
                EncryptedFieldValue.DataCase.INT_VALUE ->
                    DecodedField(LogicalType.INTEGER, message.intValue.toBigInteger())
                EncryptedFieldValue.DataCase.LONG_VALUE ->
                    DecodedField(LogicalType.INTEGER, message.longValue.toBigInteger())
                EncryptedFieldValue.DataCase.BIG_INTEGER_VALUE -> {
                    if (
                        !INTEGER.matches(message.bigIntegerValue) ||
                            message.bigIntegerValue.removePrefix("-").length > 4096
                    )
                        invalid()
                    DecodedField(LogicalType.INTEGER, BigInteger(message.bigIntegerValue))
                }
                EncryptedFieldValue.DataCase.BOOLEAN_VALUE ->
                    DecodedField(LogicalType.BOOLEAN, message.booleanValue)
                EncryptedFieldValue.DataCase.DECIMAL_VALUE -> {
                    if (!DECIMAL.matches(message.decimalValue)) invalid()
                    DecodedField(LogicalType.DECIMAL, BigDecimal(message.decimalValue))
                }
                EncryptedFieldValue.DataCase.DATE_VALUE ->
                    DecodedField(LogicalType.DATE, date(message.dateValue))
                EncryptedFieldValue.DataCase.TIMESTAMP_VALUE ->
                    DecodedField(LogicalType.TIMESTAMP_TZ, offsetTimestamp(message.timestampValue))
                EncryptedFieldValue.DataCase.LOCAL_TIMESTAMP_VALUE ->
                    DecodedField(
                        LogicalType.TIMESTAMP_LOCAL,
                        localTimestamp(message.localTimestampValue),
                    )
                EncryptedFieldValue.DataCase.TIME_VALUE ->
                    DecodedField(LogicalType.TIME_LOCAL, localTime(message.timeValue))
                EncryptedFieldValue.DataCase.OFFSET_TIME_VALUE ->
                    DecodedField(LogicalType.TIME_TZ, offsetTime(message.offsetTimeValue))
                EncryptedFieldValue.DataCase.JSON_VALUE ->
                    DecodedField(LogicalType.JSON, parseJson(message.jsonValue.toByteArray()))
                EncryptedFieldValue.DataCase.BINARY_VALUE ->
                    DecodedField(LogicalType.BINARY, message.binaryValue.toByteArray())
                EncryptedFieldValue.DataCase.NULL_VALUE -> {
                    if (message.nullValueValue != 0) invalid()
                    DecodedField(null, null)
                }
                else -> invalid()
            }
        if (expectedType != null && result.type != null && expectedType != result.type) invalid()
        result
    }

    fun parseJson(bytes: ByteArray): JsonNode = safely {
        if (bytes.size > maxPayloadBytes) invalid()
        val text =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        val node = mapper.readTree(text) ?: invalid()
        if (!node.isObject && !node.isArray) invalid()
        node
    }

    private fun validateJsonNumbers(node: JsonNode) {
        if (node.isFloatingPointNumber && !node.isBigDecimal) invalid()
        if (node.isContainerNode) node.elements().forEachRemaining { validateJsonNumbers(it) }
    }

    private fun text(value: Any): String =
        when (value) {
            is String -> value
            is JsonNode -> if (value.isTextual) value.textValue() else invalid()
            else -> invalid()
        }.also { value ->
            // UTF-8 replacement of an unpaired surrogate would lose information.
            Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .encode(java.nio.CharBuffer.wrap(value))
        }

    private fun textOrTemporal(value: Any): String =
        when (value) {
            is String,
            is JsonNode -> text(value)
            is LocalDate,
            is LocalDateTime,
            is OffsetDateTime,
            is LocalTime,
            is OffsetTime -> value.toString()
            else -> invalid()
        }

    // v1 domain: Python-compatible years 0001–9999 and at most microsecond precision.
    private fun date(value: String) = LocalDate.parse(value).also { checkYear(it.year) }

    private fun localTimestamp(value: String) =
        LocalDateTime.parse(value).also {
            checkYear(it.year)
            checkNanos(it.nano)
        }

    private fun offsetTimestamp(value: String) =
        OffsetDateTime.parse(value).also {
            checkYear(it.year)
            checkNanos(it.nano)
            checkOffset(it.offset.totalSeconds)
        }

    private fun localTime(value: String) = LocalTime.parse(value).also { checkNanos(it.nano) }

    private fun offsetTime(value: String) =
        OffsetTime.parse(value).also {
            checkNanos(it.nano)
            checkOffset(it.offset.totalSeconds)
        }

    private fun checkYear(year: Int) {
        if (year !in 1..9999) invalid()
    }

    private fun checkNanos(nanos: Int) {
        if (nanos % 1000 != 0) invalid()
    }

    private fun checkOffset(seconds: Int) {
        if (seconds % 60 != 0) invalid()
    }

    private inline fun <T> safely(block: () -> T): T =
        try {
            block()
        } catch (_: RuntimeException) {
            throw PayloadCodecException("Invalid or unsupported typed payload")
        } catch (_: IOException) {
            // Parsing exceptions may contain plaintext; return a fixed, non-payload diagnostic.
            throw PayloadCodecException("Invalid or unsupported typed payload")
        }

    private fun invalid(): Nothing =
        throw PayloadCodecException("Invalid or unsupported typed payload")

    companion object {
        private val INT_MIN = Int.MIN_VALUE.toBigInteger()
        private val INT_MAX = Int.MAX_VALUE.toBigInteger()
        private val LONG_MIN = Long.MIN_VALUE.toBigInteger()
        private val LONG_MAX = Long.MAX_VALUE.toBigInteger()
        private val INTEGER = Regex("-?(0|[1-9][0-9]*)")
        private val DECIMAL = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        private val LOCAL_TIME =
            DateTimeFormatterBuilder()
                .appendPattern("HH:mm:ss")
                .appendFraction(ChronoField.NANO_OF_SECOND, 6, 6, true)
                .toFormatter()
        private val OFFSET_TIME =
            DateTimeFormatterBuilder()
                .append(LOCAL_TIME)
                .appendOffset("+HH:MM", "+00:00")
                .toFormatter()
        private val LOCAL_TIMESTAMP =
            DateTimeFormatterBuilder()
                .append(DateTimeFormatter.ISO_LOCAL_DATE)
                .appendLiteral('T')
                .append(LOCAL_TIME)
                .toFormatter()
        private val OFFSET_TIMESTAMP =
            DateTimeFormatterBuilder()
                .append(LOCAL_TIMESTAMP)
                .appendOffset("+HH:MM", "+00:00")
                .toFormatter()
    }
}
