/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mysql

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The files that the connector sends to MySQL with `LOAD DATA LOCAL INFILE`.
 *
 * They live in one directory of their own, and the driver is configured to send files from that
 * directory only (`allowLoadLocalInfileInPath`).
 */
internal object MySQLLoadFiles {
    // The driver compares real paths, so the directory is resolved once here.
    val directory: Path by lazy {
        Files.createTempDirectory("airbyte-destination-mysql-load").toRealPath()
    }

    fun create(tableName: String?): File =
        Files.createTempFile(directory, "$tableName-", ".tmp").toFile()
}
