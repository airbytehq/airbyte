/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.fusion

import java.nio.file.Path
import java.util.concurrent.CompletableFuture

interface FusionUploader : AutoCloseable {
    fun upload(path: Path, key: String, metadata: Map<String, String>): CompletableFuture<*>

    fun uploadJson(bytes: ByteArray, key: String): CompletableFuture<*>
}
