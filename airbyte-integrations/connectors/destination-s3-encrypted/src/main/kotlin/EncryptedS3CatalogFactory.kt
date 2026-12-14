/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.Operation
import io.airbyte.cdk.load.command.DefaultDestinationCatalogFactory
import io.airbyte.cdk.load.command.DestinationCatalog
import io.airbyte.cdk.load.command.DestinationStreamFactory
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.DestinationSyncMode
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Value
import jakarta.inject.Named
import jakarta.inject.Singleton

/** Older Platforms omit generation fields for destinations that disable refresh. */
@Factory
class EncryptedS3CatalogFactory {
    @Singleton
    @Replaces(value = DestinationCatalog::class, factory = DefaultDestinationCatalogFactory::class)
    fun catalog(
        catalog: ConfiguredAirbyteCatalog,
        streamFactory: DestinationStreamFactory,
        @Value("\${${Operation.PROPERTY}}") operation: String,
        @Named("checkNamespace") checkNamespace: String?,
        namespaceMapper: NamespaceMapper,
    ): DestinationCatalog {
        if (operation != "check") normalizeAppendCatalog(catalog)
        return DefaultDestinationCatalogFactory().getDestinationCatalog(
            catalog, streamFactory, operation, checkNamespace, namespaceMapper
        )
    }
}

internal fun normalizeAppendCatalog(catalog: ConfiguredAirbyteCatalog) {
    for (stream in catalog.streams) {
        if (stream.destinationSyncMode != DestinationSyncMode.APPEND || stream.includeFiles != true ||
            (stream.minimumGenerationId != null && stream.minimumGenerationId != 0L) ||
            ((stream.generationId == null) != (stream.minimumGenerationId == null))) {
            throw ConfigErrorException("Encrypted S3 requires File Transfer Append without refresh")
        }
        if (stream.generationId == null) {
            stream.withGenerationId(0L).withMinimumGenerationId(0L)
        }
        if (stream.syncId == null) stream.withSyncId(0L)
    }
}
