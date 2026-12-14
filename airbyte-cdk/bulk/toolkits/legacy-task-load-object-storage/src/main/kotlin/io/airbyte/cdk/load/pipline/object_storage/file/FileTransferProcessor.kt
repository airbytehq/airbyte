/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.load.pipline.object_storage.file

import io.airbyte.cdk.load.file.object_storage.RemoteObject
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.cdk.load.pipline.object_storage.ObjectKey

/** Optional connector hook. No crypto or application-specific API belongs in the CDK. */
interface FileTransferProcessor {
    suspend fun prepare(
        stagingPath: String,
        size: Long,
        objectKey: String,
        record: DestinationRecordRaw,
    ): PreparedFileTransfer

    fun uploadMetadata(key: ObjectKey): Map<String, String>

    fun readingFinished(prepared: PreparedFileTransfer) {}

    suspend fun completed(remote: RemoteObject<*>, record: DestinationRecordRaw)
}

/** In-process preparation result; the connector validates provenance before upload. */
data class PreparedFileTransfer(
    val localPath: String,
    val objectKey: String,
    val size: Long,
    val metadata: Map<String, String>,
)
