/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.write.transform

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.load.dataflow.transform.medium.ConversionInput
import io.airbyte.cdk.load.dataflow.transform.medium.JsonConverter
import io.airbyte.cdk.load.message.DestinationRecordJsonSource
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.integrations.destination.postgres.encryption.requireConfig
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteRecordMessage
import jakarta.inject.Singleton

data class PreparedSecureRecord(val values: ObjectNode, val masked: DestinationRecordRaw)

/**
 * Delegate clear fields to pinned CDK 1.1.9 JsonConverter after removing protected source values.
 */
@Singleton
class SecurePostgresJsonConverter(private val baseline: JsonConverter) {
    fun prepare(raw: DestinationRecordRaw, hidden: Set<String>): PreparedSecureRecord {
        val source = (raw.rawData as DestinationRecordJsonSource).source
        requireConfig(source.record.data is ObjectNode, "Expected an object record")
        val values = source.record.data as ObjectNode
        val masked = values.deepCopy().also { it.remove(hidden) }
        val record =
            AirbyteRecordMessage()
                .withData(masked)
                .withEmittedAt(source.record.emittedAt)
                .withStream(source.record.stream)
                .withNamespace(source.record.namespace)
                .withMeta(source.record.meta)
        return PreparedSecureRecord(
            values,
            raw.copy(
                rawData =
                    DestinationRecordJsonSource(
                        AirbyteMessage().withType(AirbyteMessage.Type.RECORD).withRecord(record),
                    ),
            ),
        )
    }

    fun convert(input: ConversionInput) = baseline.convert(input)
}
