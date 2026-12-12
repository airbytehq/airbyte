/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.gcs_data_lake.catalog

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.toolkits.iceberg.parquet.io.IcebergUtil
import io.mockk.every
import io.mockk.mockk
import java.net.InetSocketAddress
import org.apache.iceberg.CatalogProperties
import org.apache.iceberg.CatalogUtil
import org.apache.iceberg.PartitionSpec
import org.apache.iceberg.Schema
import org.apache.iceberg.TableMetadata
import org.apache.iceberg.catalog.Catalog
import org.apache.iceberg.catalog.TableIdentifier
import org.apache.iceberg.gcp.GCPProperties
import org.apache.iceberg.gcp.gcs.GCSFileIO
import org.apache.iceberg.rest.credentials.ImmutableCredential
import org.apache.iceberg.rest.responses.LoadTableResponse
import org.apache.iceberg.rest.responses.LoadTableResponseParser
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class GcsDataLakeCatalogUtilTest {

    @Test
    fun testCloudCatalogUsesLocalFileIo() {
        val tableLocation = "gs://bucket/namespace/table"
        val tableResponse =
            LoadTableResponse.builder()
                .withTableMetadata(
                    TableMetadata.newTableMetadata(
                        Schema(),
                        PartitionSpec.unpartitioned(),
                        tableLocation,
                        emptyMap(),
                    ),
                )
                .addConfig(GCPProperties.GCS_SERVICE_HOST, "https://table.example.com")
                .addCredential(
                    ImmutableCredential.builder()
                        .prefix("gs://bucket")
                        .putConfig(GCPProperties.GCS_OAUTH2_TOKEN, "catalog-token")
                        .build(),
                )
                .build()
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/v1/config") { exchange ->
            exchange.respondWithJson(
                """
                {
                  "defaults": {},
                  "overrides": {
                    "${CatalogProperties.FILE_IO_IMPL}": "unused",
                    "${GCPProperties.GCS_OAUTH2_TOKEN}": null,
                    "${GCPProperties.GCS_PROJECT_ID}": "catalog-project",
                    "${GCPProperties.GCS_SERVICE_HOST}": "https://catalog.example.com"
                  }
                }
                """
                    .trimIndent(),
            )
        }
        server.createContext("/v1/namespaces/namespace/tables/table") { exchange ->
            exchange.respondWithJson(LoadTableResponseParser.toJson(tableResponse))
        }
        server.start()
        try {
            val cloudUtil =
                GcsDataLakeCatalogUtil(
                    mockk(),
                    featureFlags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
            val props =
                mapOf(
                    CatalogUtil.ICEBERG_CATALOG_TYPE to CatalogUtil.ICEBERG_CATALOG_TYPE_REST,
                    CatalogProperties.URI to "http://localhost:${server.address.port}",
                    CatalogProperties.FILE_IO_IMPL to GCSFileIO::class.java.name,
                    GCPProperties.GCS_PROJECT_ID to "connector-project",
                    GCPProperties.GCS_OAUTH2_TOKEN to "connector-token",
                )
            (cloudUtil.createCatalog("test-catalog", props) as PinnedGcsRestCatalog).use { catalog
                ->
                Assertions.assertEquals("test-catalog", catalog.name())
                val io = catalog.loadTable(TableIdentifier.of("namespace", "table")).io()
                Assertions.assertEquals(
                    mapOf(
                        GCPProperties.GCS_PROJECT_ID to "connector-project",
                        GCPProperties.GCS_OAUTH2_TOKEN to "connector-token",
                    ),
                    (io as GCSFileIO).properties(),
                )
                Assertions.assertEquals(emptyList<Any>(), io.credentials())
            }
            assertThrows<ConfigErrorException> {
                cloudUtil.createCatalog(
                    "test-catalog",
                    props - GCPProperties.GCS_OAUTH2_TOKEN,
                )
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun testSelfManagedCatalogUsesDefaultIcebergFactory() {
        val icebergUtil = mockk<IcebergUtil>()
        val props = mapOf(CatalogUtil.ICEBERG_CATALOG_TYPE to CatalogUtil.ICEBERG_CATALOG_TYPE_REST)
        val catalog = mockk<Catalog>()
        every { icebergUtil.createCatalog("test-catalog", props) } returns catalog

        Assertions.assertSame(
            catalog,
            GcsDataLakeCatalogUtil(icebergUtil).createCatalog("test-catalog", props),
        )
    }

    private fun HttpExchange.respondWithJson(json: String) {
        val response = json.toByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(200, response.size.toLong())
        responseBody.use { it.write(response) }
    }
}
