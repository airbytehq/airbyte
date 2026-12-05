/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.gcs_data_lake

import io.airbyte.cdk.load.schema.ColumnNameResolver
import io.airbyte.cdk.load.schema.TableSchemaFactory
import io.airbyte.cdk.load.schema.TableSchemaMapper
import io.airbyte.cdk.load.table.DefaultTempTableNameGenerator
import io.airbyte.cdk.load.table.TempTableNameGenerator
import io.airbyte.integrations.destination.gcs_data_lake.schema.GcsDataLakeTableSchemaMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.Environment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Boots the connector's Micronaut context (no network access) and checks that the schema mapping
 * beans resolve without a connector-local [TempTableNameGenerator] bean, i.e. the CDK's
 * [DefaultTempTableNameGenerator] singleton is picked up.
 */
internal class GcsDataLakeBeanWiringTest {
    private fun withContext(block: (ApplicationContext) -> Unit) {
        val config =
            """
            {
              "gcs_bucket_name": "bucket",
              "service_account_json": "{}",
              "warehouse_location": "gs://bucket/warehouse",
              "main_branch_name": "main",
              "namespace": "default",
              "catalog_type": {
                "catalog_type": "BIGLAKE",
                "catalog_name": "test-catalog"
              }
            }
            """
                .trimIndent()
        ApplicationContext.run(
                mapOf(
                    "airbyte.connector.operation" to "write",
                    "airbyte.connector.config.json" to config,
                ),
                Environment.TEST,
            )
            .use(block)
    }

    @Test
    fun `schema mapping beans resolve to the connector mapper`() = withContext { context ->
        val mapper = context.getBean(TableSchemaMapper::class.java)
        assertTrue(mapper is GcsDataLakeTableSchemaMapper)
        // getBean throws if a bean is missing; the assertion pins the generator to the CDK
        // singleton.
        assertEquals(
            DefaultTempTableNameGenerator::class.java,
            context.getBean(TempTableNameGenerator::class.java).javaClass,
        )
        context.getBean(TableSchemaFactory::class.java)
        context.getBean(ColumnNameResolver::class.java)
    }
}
