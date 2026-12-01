/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import java.nio.file.Path

interface ArchiveUploader {
    suspend fun validateCredentials()

    /**
     * Upload an immutable, closed file, awaiting final object completion. All readers are stopped
     * on return or throw, EXCEPT [ArchiveReaderStillActiveException]: retain its path and disable
     * the enclosing archive service. This exception takes precedence over cancellation during
     * cleanup. The caller owns the file and the overall download/upload/cleanup deadline.
     */
    suspend fun upload(
        path: Path,
        key: String,
        contentType: String,
        metadata: Map<String, String> = emptyMap(),
    )

    fun startStreaming(
        key: String,
        contentType: String,
        metadata: Map<String, String>,
        directory: Path? = null,
    ): StreamingArchiveUpload =
        throw UnsupportedOperationException("Streaming archive upload is not supported")

    fun close()
}

/** Only this exception means that unlinking the spool has not been proven safe. */
class ArchiveReaderStillActiveException(val path: Path, cause: Throwable) :
    IllegalStateException(
        "Archive file readers did not stop; retain spool $path and disable copying",
        cause,
    )
