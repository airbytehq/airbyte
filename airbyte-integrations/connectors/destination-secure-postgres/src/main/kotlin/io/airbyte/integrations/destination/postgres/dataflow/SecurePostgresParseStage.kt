/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.dataflow

import io.airbyte.cdk.load.dataflow.pipeline.*
import io.airbyte.cdk.load.dataflow.stages.ParseStage
import io.airbyte.cdk.load.dataflow.transform.RecordDTO
import io.airbyte.cdk.load.dataflow.transform.medium.*
import io.airbyte.cdk.load.message.DestinationRecordProtobufSource
import io.airbyte.integrations.destination.postgres.config.EncryptionPlanStore
import io.airbyte.integrations.destination.postgres.encryption.*
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import io.airbyte.integrations.destination.postgres.write.transform.*
import io.micronaut.context.annotation.Replaces
import jakarta.inject.Named
import jakarta.inject.Singleton

@Singleton
@Named("parse")
@Replaces(ParseStage::class)
class SecurePostgresParseStage(
    jsonConverter: JsonConverter,
    protobufConverter: ProtobufConverter,
    private val json: SecurePostgresJsonConverter,
    private val protobuf: SecurePostgresProtobufConverter,
    private val config: PostgresConfiguration,
    private val store: EncryptionPlanStore,
    private val runtime: EncryptionRuntime,
    private val guard: EncryptionRecordGuard,
) : DataFlowStage {
    private val baseline = ParseStage(jsonConverter, protobufConverter)

    private data class PreparedPlan(
        val plan: EncryptionPlan,
        val validator: StrictRecordValidator,
        val encryptor: JsonRecordEncryptor,
    )

    private val plans by lazy {
        val compiled = store.get()
        requireConfig(
            compiled.rawTablesOnly == config.legacyRawTablesOnly,
            "Compiled storage mode differs from destination configuration",
        )
        EncryptionRuntime.validateSupported(compiled)
        compiled.catalog.streams.associate { stream ->
            val identity = StreamIdentity(stream.unmappedNamespace, stream.unmappedName)
            val plan = compiled.plans.getValue(identity)
            identity to
                PreparedPlan(
                    plan,
                    StrictRecordValidator(stream.tableSchema.columnSchema.inputSchema),
                    JsonRecordEncryptor(
                        plan,
                        stream.tableSchema.columnSchema.inputToFinalColumnNames,
                        compiled.rawTablesOnly,
                    ),
                )
        }
    }

    override suspend fun apply(input: DataFlowStageIO): DataFlowStageIO {
        if (config.encryption?.enabled != true) return baseline.apply(input)
        val compiled = store.get()
        val raw = input.raw!!
        val preparedPlan =
            plans[StreamIdentity(raw.stream.unmappedNamespace, raw.stream.unmappedName)]
        requireConfig(preparedPlan != null, "Record stream has no compiled encryption plan")
        val (plan, validator, encryptor) = preparedPlan!!
        requireConfig(
            plan.mappedIdentity ==
                StreamIdentity(
                    raw.stream.mappedDescriptor.namespace,
                    raw.stream.mappedDescriptor.name,
                ),
            "Record stream mapping differs from encryption plan",
        )
        val isProto = raw.rawData is DestinationRecordProtobufSource
        val prepared =
            if (isProto) protobuf.prepare(raw, encryptor.hidden)
            else json.prepare(raw, encryptor.hidden)
        validator.validate(prepared.values)
        // Encryption is outside CDK conversion catches. No record is issued until every wrap
        // succeeds.
        val encrypted =
            encryptor.transform(prepared.values, raw.airbyteRawId.toString()) { node, type, context
                ->
                runtime.encrypt(compiled, node, type, context)
            }
        val conversion = ConversionInput(prepared.masked, input.partitionKey!!)
        val fields =
            (if (isProto) protobuf.convert(conversion) else json.convert(conversion)).toMutableMap()
        fields.putAll(encrypted)
        fields[TinkFieldEncryptor.KEYSET_COLUMN] =
            EncryptedBytea.toCsvValue(
                runtime.encryptedKeyset(compiled, plan.profileId),
            )
        val dto =
            RecordDTO(
                fields.toMap(),
                input.partitionKey!!,
                raw.serializedSizeBytes,
                raw.rawData.emittedAtMs,
            )
        guard.issue(dto, raw.stream.mappedDescriptor)
        input.munged = dto
        // AggregateStage needs the stream descriptor. Retain only the masked source in stage IO.
        input.raw = prepared.masked
        return input
    }
}
