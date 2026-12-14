/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.write.transform

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.google.protobuf.NullValue
import io.airbyte.cdk.load.data.*
import io.airbyte.cdk.load.dataflow.transform.medium.ConversionInput
import io.airbyte.cdk.load.dataflow.transform.medium.ProtobufConverter
import io.airbyte.cdk.load.message.DestinationRecordProtobufSource
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.cdk.protocol.AirbyteValueProtobufDecoder
import io.airbyte.integrations.destination.postgres.encryption.*
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf.ValueCase
import jakarta.inject.Singleton
import java.math.BigDecimal
import java.math.BigInteger

/** Read source indexes/types without passing protected values through CDK's nullifying catch. */
@Singleton
class SecurePostgresProtobufConverter(private val baseline: ProtobufConverter) {
    private val decoder = AirbyteValueProtobufDecoder()
    private val codec = TypedFieldCodec()

    fun prepare(raw: DestinationRecordRaw, hidden: Set<String>): PreparedSecureRecord {
        val source = (raw.rawData as DestinationRecordProtobufSource).source
        val accessors = raw.stream.airbyteValueProxyFieldAccessors
        val data = source.record.dataList
        requireConfig(data.size <= accessors.size, "Protobuf record has undeclared values")
        val values = JsonNodeFactory.instance.objectNode()
        val masked = data.toMutableList()
        accessors.forEach { accessor ->
            data.getOrNull(accessor.index)?.let { value ->
                requireConfig(
                    value.unknownFields.asMap().isEmpty(),
                    "Unknown Protobuf input value encoding",
                )
                requireConfig(
                    value.valueCase == ValueCase.NULL ||
                        value.valueCase == ValueCase.VALUE_NOT_SET ||
                        compatible(value.valueCase, accessor.type),
                    "Protobuf value differs from source schema",
                )
                val node =
                    try {
                        node(value)
                    } catch (_: Exception) {
                        throw io.airbyte.cdk.ConfigErrorException("Invalid Protobuf source value")
                    }
                values.set<JsonNode>(accessor.name, node)
                if (accessor.name in hidden)
                    masked[accessor.index] =
                        AirbyteValueProtobuf.newBuilder().setNull(NullValue.NULL_VALUE).build()
            }
        }
        val sanitized =
            source
                .toBuilder()
                .setRecord(source.record.toBuilder().clearData().addAllData(masked))
                .build()
        return PreparedSecureRecord(
            values,
            raw.copy(rawData = DestinationRecordProtobufSource(sanitized)),
        )
    }

    private fun node(value: AirbyteValueProtobuf): JsonNode {
        if (value.valueCase == ValueCase.JSON) return codec.parseJson(value.json.toByteArray())
        val factory = JsonNodeFactory.instance
        return when (val native = decoder.decode(value)) {
            null -> factory.nullNode()
            is Boolean -> factory.booleanNode(native)
            is BigInteger -> factory.numberNode(native)
            is BigDecimal -> factory.numberNode(native)
            else -> factory.textNode(native.toString())
        }
    }

    private fun compatible(wire: ValueCase, type: AirbyteType): Boolean =
        when (type) {
            StringType -> wire == ValueCase.STRING
            IntegerType -> wire in setOf(ValueCase.INTEGER, ValueCase.BIG_INTEGER)
            NumberType -> wire in setOf(ValueCase.NUMBER, ValueCase.BIG_DECIMAL)
            BooleanType -> wire == ValueCase.BOOLEAN
            DateType -> wire == ValueCase.DATE
            TimeTypeWithTimezone -> wire == ValueCase.TIME_WITH_TIMEZONE
            TimeTypeWithoutTimezone -> wire == ValueCase.TIME_WITHOUT_TIMEZONE
            TimestampTypeWithTimezone -> wire == ValueCase.TIMESTAMP_WITH_TIMEZONE
            TimestampTypeWithoutTimezone -> wire == ValueCase.TIMESTAMP_WITHOUT_TIMEZONE
            is ObjectType,
            ObjectTypeWithEmptySchema,
            ObjectTypeWithoutSchema,
            is ArrayType,
            ArrayTypeWithoutSchema -> wire == ValueCase.JSON
            else -> false
        }

    fun convert(input: ConversionInput) = baseline.convert(input)
}
