/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.sql

import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.component.ColumnTypeChange
import io.airbyte.cdk.load.message.Meta.Companion.AIRBYTE_META_SYNC_ID
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_EXTRACTED_AT
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_GENERATION_ID
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_META
import io.airbyte.cdk.load.message.Meta.Companion.COLUMN_NAME_AB_RAW_ID
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.table.CDC_DELETED_AT_COLUMN
import io.airbyte.integrations.destination.postgres.schema.PostgresColumnManager
import io.airbyte.integrations.destination.postgres.spec.CdcDeletionMode
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import jakarta.inject.Singleton
import kotlin.collections.forEach

internal const val COUNT_TOTAL_ALIAS = "total"
internal const val TABLE_IS_EMPTY_ALIAS = "is_empty"

private const val CURSOR_INDEX_PREFIX = "idx_cursor_"
private const val PRIMARY_KEY_INDEX_PREFIX = "idx_pk_"
private const val EXTRACTED_AT_INDEX_PREFIX = "idx_extracted_at_"
private const val RAW_ID_INDEX_PREFIX = "idx_raw_id_"
private const val SYNC_ID_INDEX_PREFIX = "idx_sync_id_"

@Singleton
class PostgresDirectLoadSqlGenerator(
    private val columnManager: PostgresColumnManager,
    private val postgresConfiguration: PostgresConfiguration,
) {

    private val dropTableSuffix: String =
        if (postgresConfiguration.dropCascade == true) " CASCADE" else ""

    companion object {
        private const val DEDUPED_TABLE_ALIAS = "deduped_source"
        private val EXTRACTED_AT_COLUMN_NAME = quoteIdentifier(COLUMN_NAME_AB_EXTRACTED_AT)
        private val RAW_ID_COLUMN_NAME = quoteIdentifier(COLUMN_NAME_AB_RAW_ID)
        private val META_COLUMN_NAME = quoteIdentifier(COLUMN_NAME_AB_META)
        private val DELETED_AT_COLUMN_NAME = quoteIdentifier(CDC_DELETED_AT_COLUMN)

        private fun quoteIdentifier(identifier: String) = "\"${identifier}\""
    }

    /**
     * Returns a pair of (createTableSql, createIndexesSql). The table creation is wrapped in a
     * transaction while indexes are created separately to handle potential race conditions when
     * multiple streams create indexes with similar truncated names.
     */
    fun createTable(
        stream: DestinationStream,
        tableName: TableName,
        replace: Boolean,
    ): Pair<String, String> {
        val metaColumns = columnManager.getMetaColumns()
        val userColumns = getUserColumns(stream)

        // Build column declarations from the meta columns and user schema
        val columnDeclarations = buildList {
            // Add Airbyte meta columns from the column manager
            metaColumns.forEach { (columnName, columnType) ->
                val nullability = if (columnType.nullable) "" else " NOT NULL"
                add("${quoteIdentifier(columnName)} ${columnType.type}$nullability")
            }

            // Add user columns from the mapped schema
            userColumns.forEach { (columnName, columnType) ->
                val nullability = if (columnType.nullable) "" else " NOT NULL"
                add("${quoteIdentifier(columnName)} ${columnType.type}$nullability")
            }
        }
            .joinToString(",\n")

        val dropTableIfExistsStatement =
            if (replace) "DROP TABLE IF EXISTS ${getFullyQualifiedName(tableName)}$dropTableSuffix;"
            else ""
        val createTableSql =
            """
            BEGIN TRANSACTION;
            $dropTableIfExistsStatement
            CREATE TABLE IF NOT EXISTS ${getFullyQualifiedName(tableName)} (
                $columnDeclarations
            );
            COMMIT;
            """
        val createIndexesSql = createIndexes(stream, tableName)
        return Pair(createTableSql, createIndexesSql)
    }

    /**
     * Returns the user columns and their types for a stream from the pre-computed table schema. In
     * raw table mode, this returns just {_airbyte_data -> JSONB} from the final schema (as set by
     * PostgresTableSchemaMapper.toFinalSchema).
     */
    private fun getUserColumns(stream: DestinationStream): Map<String, ColumnType> {
        return stream.tableSchema.columnSchema.finalSchema
    }

    /**
     * Generates index creation statements for a table based on the stream's configuration.
     *
     * Creates up to five indexes:
     * - Primary key index (if dedupe stream with primary keys, not in raw tables mode)
     * - Cursor index (if dedupe stream with cursor field, not in raw tables mode)
     * - Extracted_at index (always created for all streams)
     * - Raw ID index on the UUID value of `_airbyte_raw_id` (always created for all streams).
     *   Readers pin one row version by its raw ID and page by it; the column is VARCHAR, so the
     *   index is on the `uuid` cast and queries must compare as `uuid` to use it. Raw IDs are
     *   always UUIDs, and the encrypted-field codec rejects any other form.
     * - Sync ID index on `(_airbyte_meta->>'sync_id')::bigint` then the raw ID uuid (always created
     *   for all streams). `sync_id` is the id of the Airbyte job that wrote the row, so a reader can
     *   fetch only the rows written after the job it last processed and page them by
     *   `(sync_id, raw_id)`. The key order matches that range scan and ordering.
     *
     * In legacyRawTablesOnly mode, primary key and cursor indexes are skipped because user-defined
     * columns don't exist at the table level (they're stored in _airbyte_data JSONB).
     */
    private fun createIndexes(stream: DestinationStream, tableName: TableName): String {
        // In raw tables mode, skip primary key and cursor indexes since those columns don't exist
        val primaryKeyIndexStatement =
            if (postgresConfiguration.legacyRawTablesOnly) {
                ""
            } else {
                val primaryKeyColumnNames = getPrimaryKeysColumnNamesQuoted(stream)
                createPrimaryKeyIndexStatement(primaryKeyColumnNames, tableName)
            }
        val cursorIndexStatement =
            if (postgresConfiguration.legacyRawTablesOnly) {
                ""
            } else {
                val cursorColumnName = getCursorColumnNameQuoted(stream)
                createCursorIndexStatement(cursorColumnName, tableName)
            }
        val extractedAtIndexStatement =
            "CREATE INDEX IF NOT EXISTS ${quoteIdentifier(getExtractedAtIndexName(tableName))} ON ${getFullyQualifiedName(tableName)} ($EXTRACTED_AT_COLUMN_NAME);"

        val rawIdIndexStatement =
            "CREATE INDEX IF NOT EXISTS ${quoteIdentifier(getRawIdIndexName(tableName))} ON ${getFullyQualifiedName(tableName)} ((${RAW_ID_COLUMN_NAME}::uuid));"

        val syncIdIndexStatement =
            "CREATE INDEX IF NOT EXISTS ${quoteIdentifier(getSyncIdIndexName(tableName))} ON ${getFullyQualifiedName(tableName)} ((($META_COLUMN_NAME->>'$AIRBYTE_META_SYNC_ID')::bigint), (${RAW_ID_COLUMN_NAME}::uuid));"

        return """
            $primaryKeyIndexStatement
            $cursorIndexStatement
            $extractedAtIndexStatement
            $rawIdIndexStatement
            $syncIdIndexStatement
        """
    }

    internal fun getPrimaryKeysColumnNames(stream: DestinationStream): List<String> {
        return stream.tableSchema.getPrimaryKey().flatten()
    }

    private fun getPrimaryKeysColumnNamesQuoted(stream: DestinationStream) =
        getPrimaryKeysColumnNames(stream).map { quoteIdentifier(it) }

    internal fun getCursorColumnName(stream: DestinationStream): String? {
        return stream.tableSchema.getCursor().firstOrNull()
    }

    private fun getCursorColumnNameQuoted(stream: DestinationStream) =
        getCursorColumnName(stream)?.let { quoteIdentifier(it) }

    internal fun recreatePrimaryKeyIndex(
        primaryKeyColumnNames: List<String>,
        tableName: TableName,
    ): String {
        val dropPrimaryKeyIndexStatement =
            dropIndex(
                indexName = getPrimaryKeyIndexName(tableName),
                schema = getNamespace(tableName),
            )

        val primaryKeyIndexStatement =
            createPrimaryKeyIndexStatement(primaryKeyColumnNames, tableName)

        return """
            $dropPrimaryKeyIndexStatement
            $primaryKeyIndexStatement
        """
    }

    private fun createPrimaryKeyIndexStatement(
        primaryKeyColumnNames: List<String>,
        tableName: TableName,
    ): String {
        return primaryKeyColumnNames
            .takeIf { it.isNotEmpty() }
            ?.let {
                "CREATE INDEX IF NOT EXISTS ${quoteIdentifier(getPrimaryKeyIndexName(tableName))} ON ${getFullyQualifiedName(tableName)} (${it.joinToString(", ")});"
            } ?: ""
    }

    internal fun recreateCursorIndex(cursorColumnName: String?, tableName: TableName): String {
        val dropCursorIndexStatement =
            dropIndex(indexName = getCursorIndexName(tableName), schema = getNamespace(tableName))
        val cursorIndexStatement = createCursorIndexStatement(cursorColumnName, tableName)

        return """
            $dropCursorIndexStatement
            $cursorIndexStatement
        """
    }

    private fun createCursorIndexStatement(
        cursorColumnName: String?,
        tableName: TableName,
    ): String {
        return cursorColumnName?.let {
            "CREATE INDEX IF NOT EXISTS ${quoteIdentifier(getCursorIndexName(tableName))} ON ${getFullyQualifiedName(tableName)} ($it);"
        } ?: ""
    }

    internal fun getPrimaryKeyIndexName(tableName: TableName): String =
        PRIMARY_KEY_INDEX_PREFIX + tableName.name

    internal fun getCursorIndexName(tableName: TableName): String =
        CURSOR_INDEX_PREFIX + tableName.name

    internal fun getExtractedAtIndexName(tableName: TableName): String =
        EXTRACTED_AT_INDEX_PREFIX + tableName.name

    internal fun getRawIdIndexName(tableName: TableName): String =
        RAW_ID_INDEX_PREFIX + tableName.name

    internal fun getSyncIdIndexName(tableName: TableName): String =
        SYNC_ID_INDEX_PREFIX + tableName.name

    fun overwriteTable(sourceTableName: TableName, targetTableName: TableName): String {
        val moveSchemaSql =
            if (sourceTableName.namespace != targetTableName.namespace) {
                "\nALTER TABLE ${getNamespace(sourceTableName)}.${getName(targetTableName)} SET SCHEMA ${getNamespace(targetTableName)};"
            } else {
                ""
            }

        return """
            BEGIN TRANSACTION;
            DROP TABLE IF EXISTS ${getFullyQualifiedName(targetTableName)}$dropTableSuffix;
            ALTER TABLE ${getFullyQualifiedName(sourceTableName)} RENAME TO ${getName(targetTableName)};$moveSchemaSql
            COMMIT;
            """
    }

    fun copyTable(
        columnNames: List<String>,
        sourceTableName: TableName,
        targetTableName: TableName,
    ): String {
        val quotedColumnNames = columnNames.joinToString(",") { quoteIdentifier(it) }
        return """
            INSERT INTO ${getFullyQualifiedName(targetTableName)} ($quotedColumnNames)
            SELECT $quotedColumnNames
            FROM ${getFullyQualifiedName(sourceTableName)};
            """
    }

    /**
     * Generates an SQL statement that upserts (merge) data from a source staging table into a
     * target table.
     *
     * The generated SQL performs the following operations in a single statement:
     * 1. **Deduplication CTE**: Deduplicates the source data based on primary keys
     * 2. **CDC Delete CTE**: If CDC hard delete is enabled and the stream contains CDC deleted
     *    records,
     * ```
     *    this CTE deletes rows from the target table.
     * ```
     * 3. **Update CTE**: Updates existing rows in the target table with newer data from the source
     * 4. **Insert Statement**: Inserts new rows from the source that don't exist in the target
     *    table.
     *
     * @throws IllegalArgumentException if the stream's import type does not contain a primary key.
     */
    fun upsertTable(
        stream: DestinationStream,
        sourceTableName: TableName,
        targetTableName: TableName,
    ): String {
        val importType = stream.tableSchema.importType as Dedupe

        if (importType.primaryKey.isEmpty()) {
            throw IllegalArgumentException("Cannot perform upsert without primary key")
        }

        val primaryKeyTargetColumns = getPrimaryKeysColumnNamesQuoted(stream)
        val cursorTargetColumn = getCursorColumnNameQuoted(stream)
        val allTargetColumns = getTargetColumnNamesForStream(stream)

        val selectDedupedQuery =
            selectDeduped(
                primaryKeyTargetColumns,
                cursorTargetColumn,
                allTargetColumns,
                sourceTableName,
            )

        val cdcHardDeleteEnabled =
            stream.tableSchema.columnSchema.inputSchema.containsKey(CDC_DELETED_AT_COLUMN) &&
                postgresConfiguration.cdcDeletionMode == CdcDeletionMode.HARD_DELETE

        val cdcDeleteQuery =
            cdcDelete(
                DEDUPED_TABLE_ALIAS,
                cursorTargetColumn,
                targetTableName,
                primaryKeyTargetColumns,
                cdcHardDeleteEnabled,
            )

        val updateExistingRowsQuery =
            updateExistingRows(
                DEDUPED_TABLE_ALIAS,
                targetTableName,
                allTargetColumns,
                primaryKeyTargetColumns,
                cursorTargetColumn,
                cdcHardDeleteEnabled,
            )

        val insertNewRowsQuery =
            insertNewRows(
                DEDUPED_TABLE_ALIAS,
                targetTableName,
                allTargetColumns,
                primaryKeyTargetColumns,
                cdcHardDeleteEnabled,
            )

        return """
            WITH $DEDUPED_TABLE_ALIAS AS (
              $selectDedupedQuery
            ),

            $cdcDeleteQuery

            updates AS (
              $updateExistingRowsQuery
            )

            $insertNewRowsQuery
            """
    }

    /**
     * Generates an INSERT statement that adds new rows from the deduplicated source that don't
     * exist in the target.
     *
     * Uses NOT EXISTS to check for existing records by primary key. If CDC hard delete is enabled,
     * filters out records marked as deleted.
     */
    internal fun insertNewRows(
        dedupTableAlias: String,
        targetTableName: TableName,
        allTargetColumns: List<String>,
        primaryKeyTargetColumns: List<String>,
        cdcHardDeleteEnabled: Boolean,
    ): String {
        val primaryKeysConditions =
            primaryKeyTargetColumns.joinToString(" AND ") { primaryKey ->
                "${getFullyQualifiedName(targetTableName)}.$primaryKey = $dedupTableAlias.$primaryKey"
            }

        val skipCdcDeletedClause =
            if (cdcHardDeleteEnabled) "AND $dedupTableAlias.$DELETED_AT_COLUMN_NAME IS NULL" else ""

        return """
            INSERT INTO ${getFullyQualifiedName(targetTableName)} (
              ${allTargetColumns.joinToString(",\n  ")}
            )
            SELECT
              ${allTargetColumns.joinToString(",\n  ") }
            FROM $dedupTableAlias
            WHERE
              NOT EXISTS (
                SELECT 1
                FROM ${getFullyQualifiedName(targetTableName)}
                WHERE $primaryKeysConditions
              )
              $skipCdcDeletedClause
        """
    }

    /**
     * Generates an UPDATE statement that updates existing rows in the target with newer data from
     * the source.
     *
     * Rows are matched by primary key and only updated if the source data is newer (determined by
     * cursor or extracted_at comparison). If CDC hard delete is enabled, skips records marked as
     * deleted.
     */
    internal fun updateExistingRows(
        dedupTableAlias: String,
        targetTableName: TableName,
        allTargetColumns: List<String>,
        primaryKeyTargetColumns: List<String>,
        cursorTargetColumn: String?,
        cdcHardDeleteEnabled: Boolean,
    ): String {
        val primaryKeysMatches =
            primaryKeyTargetColumns.joinToString(" AND ") { primaryKey ->
                "${getFullyQualifiedName(targetTableName)}.$primaryKey = $dedupTableAlias.$primaryKey"
            }

        val cursorComparison =
            buildCursorComparison(cursorTargetColumn, targetTableName, dedupTableAlias)

        val updateAssignments =
            allTargetColumns.joinToString(",\n") { columnName ->
                "$columnName = $dedupTableAlias.$columnName"
            }

        val skipCdcDeletedClause =
            if (cdcHardDeleteEnabled) "AND $dedupTableAlias.$DELETED_AT_COLUMN_NAME IS NULL" else ""
        return """
             UPDATE ${getFullyQualifiedName(targetTableName)}
             SET
                $updateAssignments
             FROM $dedupTableAlias
                WHERE $primaryKeysMatches
                    $skipCdcDeletedClause
                    AND ($cursorComparison)
        """
    }

    /**
     * Generates a CDC hard delete statement wrapped in a CTE, or returns empty string if disabled.
     *
     * Deletes rows from the target table where the source has a CDC deletion marker and the
     * deletion is newer than the target record (based on cursor or extracted_at).
     */
    internal fun cdcDelete(
        dedupTableAlias: String,
        cursorTargetColumn: String?,
        targetTableName: TableName,
        primaryKeyTargetColumns: List<String>,
        cdcHardDeleteEnabled: Boolean,
    ): String {
        if (!cdcHardDeleteEnabled) {
            return ""
        }

        val primaryKeysMatchingCondition =
            primaryKeyTargetColumns.joinToString(" AND ") { primaryKey ->
                "${getFullyQualifiedName(targetTableName)}.$primaryKey = $dedupTableAlias.$primaryKey"
            }

        // ensure we only delete if the deletion is newer
        val cursorComparison =
            buildCursorComparison(cursorTargetColumn, targetTableName, dedupTableAlias)

        val deleteStatement =
            """
            DELETE FROM ${getFullyQualifiedName(targetTableName)}
            USING $dedupTableAlias
            WHERE $primaryKeysMatchingCondition
                AND $dedupTableAlias.$DELETED_AT_COLUMN_NAME IS NOT NULL
                AND ($cursorComparison)
        """

        return """
            deleted AS (
            $deleteStatement
            ),
        """
    }

    /**
     * Builds a SQL comparison expression to determine if source data is newer than target data.
     *
     * If a cursor exists, compares cursor values with extracted_at as tiebreaker and NULL handling.
     * If no cursor, compares only extracted_at timestamps.
     */
    private fun buildCursorComparison(
        cursorTargetColumn: String?,
        targetTableName: TableName,
        dedupTableAlias: String,
    ): String {
        return if (cursorTargetColumn != null) {
            val extractedAtColumn = EXTRACTED_AT_COLUMN_NAME
            """
                  ${getFullyQualifiedName(targetTableName)}.$cursorTargetColumn < $dedupTableAlias.$cursorTargetColumn
                  OR (${getFullyQualifiedName(targetTableName)}.$cursorTargetColumn = $dedupTableAlias.$cursorTargetColumn AND ${getFullyQualifiedName(targetTableName)}.$extractedAtColumn < $dedupTableAlias.$extractedAtColumn)
                  OR (${getFullyQualifiedName(targetTableName)}.$cursorTargetColumn IS NULL AND $dedupTableAlias.$cursorTargetColumn IS NOT NULL)
                  OR (${getFullyQualifiedName(targetTableName)}.$cursorTargetColumn IS NULL AND $dedupTableAlias.$cursorTargetColumn IS NULL AND ${getFullyQualifiedName(targetTableName)}.$extractedAtColumn < $dedupTableAlias.$extractedAtColumn)
                """
        } else {
            // No cursor - use extraction timestamp only
            val extractedAtColumn = EXTRACTED_AT_COLUMN_NAME
            "${getFullyQualifiedName(targetTableName)}.$extractedAtColumn < $dedupTableAlias.$extractedAtColumn"
        }
    }

    /**
     * Generates a SELECT query that deduplicates source data using ROW_NUMBER() window function.
     *
     * Partitions by primary key and orders by cursor (if present) then extracted_at, keeping only
     * the most recent record for each unique primary key.
     */
    internal fun selectDeduped(
        primaryKeyTargetColumns: List<String>,
        cursorTargetColumn: String?,
        allTargetColumns: List<String>,
        sourceTableName: TableName,
    ): String {
        val cursorOrderClause = cursorTargetColumn?.let { "$it DESC NULLS LAST," } ?: ""

        return """
            SELECT ${allTargetColumns.joinToString(", ")}
            FROM (
              SELECT *,
                ROW_NUMBER() OVER (
                  PARTITION BY ${primaryKeyTargetColumns.joinToString( ", " )}
                  ORDER BY
                    $cursorOrderClause $EXTRACTED_AT_COLUMN_NAME DESC
                ) AS row_number
              FROM ${getFullyQualifiedName(sourceTableName)}
            ) AS deduplicated
            WHERE row_number = 1
        """
    }

    fun dropTable(tableName: TableName): String =
        "DROP TABLE IF EXISTS ${getFullyQualifiedName(tableName)}$dropTableSuffix;"

    fun countTable(tableName: TableName): String {
        return "SELECT COUNT(*) AS \"$COUNT_TOTAL_ALIAS\" FROM ${getFullyQualifiedName(tableName)};"
    }

    fun tableIsEmpty(tableName: TableName): String {
        return "SELECT NOT EXISTS(SELECT 1 FROM ${getFullyQualifiedName(tableName)} LIMIT 1) AS \"$TABLE_IS_EMPTY_ALIAS\";"
    }

    fun createNamespace(namespace: String): String {
        return "CREATE SCHEMA IF NOT EXISTS ${quoteIdentifier(namespace)};"
    }

    fun getGenerationId(tableName: TableName): String =
        "SELECT \"${COLUMN_NAME_AB_GENERATION_ID}\" FROM ${getFullyQualifiedName(tableName)} LIMIT 1;"

    fun getTableSchema(tableName: TableName): String =
        """
        SELECT column_name, data_type, is_nullable
        FROM information_schema.columns
        WHERE table_schema = '${tableName.namespace.replace("'", "''")}'
        AND table_name = '${tableName.name.replace("'", "''")}'
        ORDER BY ordinal_position;
        """

    /**
     * Generates SQL to query for the columns in the primary key index. The query returns column
     * names in the order they appear in the index.
     *
     * @param tableName The table to query the index for
     * @return SQL query that returns column names in the primary key index
     */
    fun getPrimaryKeyIndexColumns(tableName: TableName): String =
        getIndexColumns(
            indexName = getPrimaryKeyIndexName(tableName),
            namespace = tableName.namespace,
        )

    /**
     * Generates SQL to query for the column in the cursor index.
     *
     * @param tableName The table to query the index for
     * @return SQL query that returns column name in the cursor index
     */
    fun getCursorIndexColumn(tableName: TableName): String =
        getIndexColumns(indexName = getCursorIndexName(tableName), namespace = tableName.namespace)

    private fun getIndexColumns(indexName: String, namespace: String): String =
        """
        SELECT a.attname AS column_name
        FROM pg_index i
        JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey)
        JOIN pg_class c ON c.oid = i.indexrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE c.relname = '${indexName.replace("'", "''")}'
        AND n.nspname = '${namespace.replace("'", "''")}'
        ORDER BY array_position(i.indkey, a.attnum);
        """

    private fun dropIndex(indexName: String, schema: String): String =
        "DROP INDEX IF EXISTS $schema.${quoteIdentifier(indexName)}$dropTableSuffix;"

    fun copyFromCsv(tableName: TableName): String =
        """
        COPY ${getFullyQualifiedName(tableName)}
        FROM STDIN
        WITH (FORMAT csv)
        """

    fun addMetaColumns(
        tableName: TableName,
        columns: Map<String, ColumnType>,
    ): String {
        val fullyQualifiedTableName = getFullyQualifiedName(tableName)
        val clauses = columns.map { (name, columnType) ->
            // Note: we intentionally don't set NOT NULL.
            // We're adding a new column, and preexisting records have no value for it.
            "ALTER TABLE $fullyQualifiedTableName ADD COLUMN IF NOT EXISTS ${quoteIdentifier(name)} ${columnType.type};"
        }

        return """
            BEGIN TRANSACTION;
            ${clauses.joinToString("\n")}
            COMMIT;
        """
    }

    fun matchSchemas(
        tableName: TableName,
        columnsToAdd: Map<String, ColumnType>,
        columnsToModify: Map<String, ColumnTypeChange>,
        recreatePrimaryKeyIndex: Boolean,
        primaryKeyColumnNames: List<String>,
        recreateCursorIndex: Boolean,
        cursorColumnName: String?,
    ): String {
        val clauses = mutableSetOf<String>()
        val fullyQualifiedTableName = getFullyQualifiedName(tableName)

        columnsToAdd.forEach { (name, columnType) ->
            // Note: we intentionally don't set NOT NULL.
            // We're adding a new column, and we don't know what constitutes a reasonable
            // default value for preexisting records.
            clauses.add(
                "ALTER TABLE $fullyQualifiedTableName ADD COLUMN ${quoteIdentifier(name)} ${columnType.type};",
            )
        }

        columnsToModify.forEach { (name, typeChange) ->
            val oldType = typeChange.originalType.type
            val newType = typeChange.newType.type
            val quotedName = quoteIdentifier(name)

            val usingClause =
                when {
                    // Converting to jsonb from any type
                    newType == "jsonb" -> "USING to_jsonb($quotedName)"
                    // Converting from jsonb to varchar/text - extract text value without JSON
                    // quotes
                    oldType == "jsonb" &&
                        (newType == "varchar" ||
                            newType == "text" ||
                            newType == "character varying") -> "USING $quotedName #>> '{}'"
                    // Standard cast for other conversions
                    else -> "USING $quotedName::$newType"
                }
            clauses.add(
                "ALTER TABLE $fullyQualifiedTableName ALTER COLUMN $quotedName TYPE $newType $usingClause;",
            )
        }

        if (recreatePrimaryKeyIndex) {
            val quotedPrimaryKeyColumnNames = primaryKeyColumnNames.map { quoteIdentifier(it) }
            clauses.add(recreatePrimaryKeyIndex(quotedPrimaryKeyColumnNames, tableName))
        }

        if (recreateCursorIndex) {
            val quotedCursorColumnName = cursorColumnName?.let { quoteIdentifier(it) }
            clauses.add(recreateCursorIndex(quotedCursorColumnName, tableName))
        }

        return """
            BEGIN TRANSACTION;
            ${clauses.joinToString("\n")}
            COMMIT;
        """
    }

    private fun getFullyQualifiedName(tableName: TableName): String =
        "${getNamespace(tableName)}.${getName(tableName)}"

    private fun getNamespace(tableName: TableName): String {
        return if (tableName.namespace.isNullOrBlank()) {
            quoteIdentifier("public")
        } else {
            quoteIdentifier(tableName.namespace)
        }
    }

    private fun getName(tableName: TableName): String = quoteIdentifier(tableName.name)

    private fun getTargetColumnNamesForStream(
        stream: DestinationStream,
    ): List<String> {
        val metaColumnNames = columnManager.getMetaColumnNames().map { quoteIdentifier(it) }
        val userColumnNames = getUserColumns(stream).keys.map { quoteIdentifier(it) }
        return metaColumnNames + userColumnNames
    }
}
