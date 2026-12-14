/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.dataflow.transform.RecordDTO
import jakarta.inject.Singleton
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * In-process provenance assertion, not a ciphertext authenticator. Entries don't retain records.
 */
@Singleton
class EncryptionRecordGuard {
    private val issued =
        WeakHashMap<RecordDTO, Pair<WeakReference<RecordDTO>, DestinationStream.Descriptor>>()

    @Synchronized
    internal fun issue(record: RecordDTO, stream: DestinationStream.Descriptor) {
        issued[record] = WeakReference(record) to stream
    }

    @Synchronized
    fun consume(record: RecordDTO, stream: DestinationStream.Descriptor) {
        val proof =
            issued.remove(record)
                ?: throw io.airbyte.cdk.ConfigErrorException(
                    "Record did not pass the secure parse stage",
                )
        requireConfig(
            proof.first.get() === record,
            "Record did not pass the secure parse stage",
        )
        requireConfig(proof.second == stream, "Record secure-parse stream mismatch")
    }
}
