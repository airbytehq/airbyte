/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.databricks.sql

import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.component.ColumnType
import io.airbyte.cdk.load.data.FieldType
import io.airbyte.cdk.load.data.StringType
import io.airbyte.cdk.load.schema.model.ColumnSchema
import io.airbyte.cdk.load.schema.model.StreamTableSchema
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.schema.model.TableNames
import io.airbyte.integrations.destination.databricks.spec.CdcDeletionMode
import io.airbyte.integrations.destination.databricks.spec.DatabricksConfiguration
import io.airbyte.integrations.destination.databricks.spec.PersonalAccessTokenConfiguration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class DatabricksSqlGeneratorTest {

    private val sqlGenerator =
        DatabricksSqlGenerator(
            DatabricksConfiguration(
                hostname = "test.cloud.databricks.com",
                httpPath = "sql/1.0/warehouses/abc123",
                port = "443",
                database = "test_catalog",
                schema = "test_schema",
                authType = PersonalAccessTokenConfiguration("test-token"),
                purgeStagingData = true,
                acceptTerms = true,
                cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
            ),
        )

    @Test
    fun `dropStagingVolume drops the expected fully qualified volume`() {
        val tableName = TableName(namespace = "test_schema", name = "my_table")

        assertEquals(
            "DROP VOLUME IF EXISTS `test_catalog`.`test_schema`.`my_table_staging`",
            sqlGenerator.dropStagingVolume(tableName),
        )
    }

    @Test
    fun `dropStagingVolume targets the same volume as createStagingVolume`() {
        val tableName = TableName(namespace = "test_schema", name = "my_table")

        val createdVolumeName =
            sqlGenerator.createStagingVolume(tableName).removePrefix("CREATE VOLUME IF NOT EXISTS ")
        val droppedVolumeName =
            sqlGenerator.dropStagingVolume(tableName).removePrefix("DROP VOLUME IF EXISTS ")

        assertEquals(createdVolumeName, droppedVolumeName)
    }

    @Test
    fun `upsertTable dedup helper column does not collide with a row_number user column`() {
        val sourceTableName = TableName(namespace = "test_schema", name = "my_table_tmp")
        val targetTableName = TableName(namespace = "test_schema", name = "my_table")
        val tableSchema =
            StreamTableSchema(
                tableNames =
                    TableNames(finalTableName = targetTableName, tempTableName = sourceTableName),
                columnSchema =
                    ColumnSchema(
                        inputToFinalColumnNames =
                            mapOf(
                                "id" to "id",
                                "updated_at" to "updated_at",
                                "row_number" to "row_number",
                            ),
                        finalSchema =
                            mapOf(
                                "id" to ColumnType("BIGINT", false),
                                "updated_at" to ColumnType("TIMESTAMP", true),
                                "row_number" to ColumnType("BIGINT", true),
                            ),
                        inputSchema =
                            mapOf(
                                "id" to FieldType(StringType, nullable = false),
                                "updated_at" to FieldType(StringType, nullable = true),
                                "row_number" to FieldType(StringType, nullable = true),
                            ),
                    ),
                importType =
                    Dedupe(primaryKey = listOf(listOf("id")), cursor = listOf("updated_at")),
            )

        val sql = sqlGenerator.upsertTable(tableSchema, sourceTableName, targetTableName)

        assertTrue(sql.contains(") AS _airbyte_row_number"))
        assertTrue(sql.contains("WHERE _airbyte_row_number = 1"))
        assertFalse(sql.contains("AS row_number"))
        assertTrue(sql.contains("final.`row_number` = staging.`row_number`"))
    }
}
