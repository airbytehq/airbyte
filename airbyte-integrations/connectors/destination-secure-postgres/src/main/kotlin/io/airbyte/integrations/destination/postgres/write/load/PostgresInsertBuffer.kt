/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.write.load

import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.integrations.destination.postgres.client.PostgresAirbyteClient
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.deleteIfExists
import kotlin.io.path.pathString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVPrinter

private val logger = KotlinLogging.logger {}

internal val CSV_FORMAT = CSVFormat.DEFAULT
internal const val DEFAULT_FLUSH_LIMIT = 1000

class PostgresInsertBuffer(
    private val tableName: TableName,
    val columns: List<String>,
    private val postgresClient: PostgresAirbyteClient,
    val postgresConfiguration: PostgresConfiguration,
    private val flushLimit: Int = DEFAULT_FLUSH_LIMIT,
) : AutoCloseable {

    /** Read-only lifecycle inspection; callers must not log or retain file contents. */
    var csvFilePath: Path? = null
        private set

    internal var recordCount = 0

    private var csvPrinter: CSVPrinter? = null

    private val postgresRecordFormatter: PostgresRecordFormatter =
        when (postgresConfiguration.legacyRawTablesOnly) {
            true -> PostgresRawRecordFormatter(columns)
            else -> PostgresSchemaRecordFormatter(columns)
        }

    fun accumulate(recordFields: Map<String, AirbyteValue>) {
        if (csvFilePath == null) {
            val csvFile = createCsvFile()
            csvFilePath = csvFile.toPath()
            csvPrinter = CSVPrinter(csvFile.bufferedWriter(Charsets.UTF_8), CSV_FORMAT)
        }

        writeToCsvFile(recordFields)
    }

    suspend fun flush() {
        csvFilePath?.let { filePath ->
            try {
                currentCoroutineContext().ensureActive()
                csvPrinter?.flush()
                logger.info { "Beginning insert into ${tableName.namespace}.${tableName.name}" }
                // Copy the data from the CSV file into the table using COPY command
                runInterruptible(Dispatchers.IO) {
                    postgresClient.copyFromCsv(tableName, filePath.pathString)
                }
                logger.info {
                    "Finished insert of $recordCount row(s) into ${tableName.namespace}.${tableName.name}"
                }
            } finally {
                close()
            }
        } ?: logger.warn { "CSV file path is not set: nothing to upload." }
    }

    private fun createCsvFile(): File {
        val csvFile =
            Files.createTempFile(
                    "secure-postgres-",
                    ".csv",
                    PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rw-------"),
                    ),
                )
                .toFile()
        csvFile.deleteOnExit()
        return csvFile
    }

    /** Explicit cleanup for an abandoned buffer; flush also calls this on failure/cancellation. */
    override fun close() {
        val printer = csvPrinter
        val path = csvFilePath
        csvPrinter = null
        csvFilePath = null
        recordCount = 0
        try {
            printer?.close()
        } finally {
            path?.deleteIfExists()
        }
    }

    private fun writeToCsvFile(record: Map<String, AirbyteValue>) {
        csvPrinter?.let {
            it.printRecord(postgresRecordFormatter.format(record))
            recordCount++
            if ((recordCount % flushLimit) == 0) {
                it.flush()
            }
        }
    }
}
