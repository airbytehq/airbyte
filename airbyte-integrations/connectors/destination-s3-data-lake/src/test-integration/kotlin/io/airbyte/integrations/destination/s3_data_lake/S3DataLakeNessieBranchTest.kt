/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake

import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.data.AirbyteValueCoercer
import io.airbyte.cdk.load.test.util.IntegrationTest
import io.airbyte.cdk.load.toolkits.iceberg.parquet.SimpleTableIdGenerator
import io.airbyte.cdk.load.toolkits.iceberg.parquet.io.IcebergUtil
import io.airbyte.integrations.destination.s3_data_lake.catalog.S3DataLakeUtil
import io.airbyte.integrations.destination.s3_data_lake.spec.DEFAULT_CATALOG_NAME
import io.airbyte.integrations.destination.s3_data_lake.spec.S3DataLakeSpecification
import java.net.URI
import org.apache.iceberg.CatalogProperties
import org.apache.iceberg.Schema
import org.apache.iceberg.catalog.Catalog
import org.apache.iceberg.inmemory.InMemoryFileIO
import org.apache.iceberg.types.Types
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.projectnessie.client.NessieClientBuilder
import org.projectnessie.client.api.NessieApiV2
import org.projectnessie.model.Branch
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName

/**
 * Verifies that `main_branch_name` selects the Nessie branch that tables are committed to. Creates
 * the namespace and table the same way `S3DataLakeStreamLoader` does instead of running a full
 * sync, because the dockerized destination used in CI can't reach a Nessie container started by the
 * test. Table metadata is written with Iceberg's in-memory FileIO, so the test only needs Nessie.
 */
class S3DataLakeNessieBranchTest {
    private val tableIdGenerator = SimpleTableIdGenerator()
    private val icebergUtil = IcebergUtil(tableIdGenerator, AirbyteValueCoercer())
    private val s3DataLakeUtil = S3DataLakeUtil(icebergUtil, null)

    @Test
    fun testTablesAreCommittedToConfiguredBranch() {
        val namespace = IntegrationTest.generateRandomNamespace()
        val branchName = "${namespace}_branch"
        createNessieBranch(branchName)
        val stream = DestinationStream.Descriptor(namespace, "test_stream")
        val tableIdentifier = tableIdGenerator.toTableIdentifier(stream)

        withCatalog(branchName) { catalog ->
            s3DataLakeUtil.createNamespaceWithGlueHandling(stream, catalog)
            icebergUtil.createTable(
                stream,
                catalog,
                Schema(Types.NestedField.required(1, "id", Types.IntegerType.get())),
            )
        }

        withCatalog(branchName) { assertTrue(it.tableExists(tableIdentifier)) }
        withCatalog("main") { assertFalse(it.tableExists(tableIdentifier)) }
    }

    private fun withCatalog(mainBranchName: String, block: (Catalog) -> Unit) {
        val spec =
            ValidatedJsonUtils.parseOne(
                S3DataLakeSpecification::class.java,
                """
                {
                  "catalog_type": {
                    "catalog_type": "NESSIE",
                    "server_uri": "${nessieUri()}",
                    "namespace": "unused"
                  },
                  "s3_bucket_name": "unused",
                  "s3_bucket_region": "us-east-1",
                  "access_key_id": "unused",
                  "secret_access_key": "unused",
                  "warehouse_location": "s3://unused/",
                  "main_branch_name": "$mainBranchName"
                }
                """,
            )
        val properties =
            s3DataLakeUtil.toCatalogProperties(S3DataLakeTestUtil.getConfig(spec)) +
                (CatalogProperties.FILE_IO_IMPL to InMemoryFileIO::class.java.name)
        val catalog = icebergUtil.createCatalog(DEFAULT_CATALOG_NAME, properties)
        try {
            block(catalog)
        } finally {
            if (catalog is AutoCloseable) {
                catalog.close()
            }
        }
    }

    private fun createNessieBranch(branchName: String) {
        NessieClientBuilder.createClientBuilderFromSystemSettings()
            .withUri(URI.create(nessieUri()))
            .build(NessieApiV2::class.java)
            .use { api ->
                val main = api.defaultBranch
                api.createReference()
                    .sourceRefName(main.name)
                    .reference(Branch.of(branchName, main.hash))
                    .create()
            }
    }

    companion object {
        private val nessie: GenericContainer<*> =
            GenericContainer(DockerImageName.parse("ghcr.io/projectnessie/nessie:0.100.0"))
                .withExposedPorts(19120)
                .waitingFor(Wait.forHttp("/api/v2/config").forPort(19120))

        private fun nessieUri() = "http://${nessie.host}:${nessie.getMappedPort(19120)}/api/v2"

        @JvmStatic
        @BeforeAll
        fun setup() {
            nessie.start()
        }

        @JvmStatic
        @AfterAll
        fun teardown() {
            nessie.stop()
        }
    }
}
