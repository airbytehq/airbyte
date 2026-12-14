/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.load.pipeline.RoundRobinInputPartitioner
import io.airbyte.cdk.load.write.object_storage.ObjectLoader
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

@Singleton
class S3V2ObjectLoader(
    config: S3V2Configuration<*>,
    @Value("\${airbyte.destination.core.file-transfer.enabled}") isLegacyFileTransfer: Boolean,
    catalog: io.airbyte.cdk.load.command.DestinationCatalog,
    @jakarta.inject.Named("dataChannelMedium") medium: io.airbyte.cdk.load.config.DataChannelMedium,
) : ObjectLoader {
    init {
        validateEncryptedMode(catalog, medium, isLegacyFileTransfer)
    }

    override val numPartWorkers: Int =
        if (isLegacyFileTransfer) {
            1
        } else {
            config.numPartWorkers
        }
    override val numUploadWorkers: Int = config.numUploadWorkers
    override val maxMemoryRatioReservedForParts: Double = config.maxMemoryRatioReservedForParts
    override val objectSizeBytes: Long = config.objectSizeBytes
    override val partSizeBytes: Long = config.partSizeBytes
}

@Singleton
@Requires(bean = S3V2ObjectLoader::class)
class S3V2RoundRobinInputPartitioner : RoundRobinInputPartitioner()

internal fun validateEncryptedMode(
    catalog: io.airbyte.cdk.load.command.DestinationCatalog,
    medium: io.airbyte.cdk.load.config.DataChannelMedium,
    legacy: Boolean,
) {
    if (
        legacy ||
            medium != io.airbyte.cdk.load.config.DataChannelMedium.STDIO ||
            catalog.streams.isEmpty() ||
            catalog.streams.any {
                !it.includeFiles ||
                    it.importType != io.airbyte.cdk.load.command.Append ||
                    it.minimumGenerationId != 0L
            }
    ) {
        throw io.airbyte.cdk.ConfigErrorException(
            "Encrypted S3 requires STDIO File Transfer and Append without refresh"
        )
    }
}
