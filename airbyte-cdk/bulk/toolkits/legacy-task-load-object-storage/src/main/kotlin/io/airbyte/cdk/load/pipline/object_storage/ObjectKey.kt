/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.load.pipline.object_storage

import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.message.WithStream

data class ObjectKey(
    override val stream: DestinationStream.Descriptor,
    val objectKey: String,
    // optional string id to differentiate between uploads with the same key
    val uploadId: String? = null,
    val fileTransfer: io.airbyte.cdk.load.pipline.object_storage.file.PreparedFileTransfer? = null,
    val isFileTransfer: Boolean = false,
) : WithStream
