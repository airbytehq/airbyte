/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.catalog

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.Append
import io.airbyte.cdk.load.command.Dedupe
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.ImportType
import io.airbyte.cdk.load.command.NamespaceMapper
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.NessieCatalogConfiguration
import io.airbyte.cdk.load.config.NamespaceDefinitionType
import io.airbyte.cdk.load.data.AirbyteValueCoercer
import io.airbyte.cdk.load.data.FieldType
import io.airbyte.cdk.load.data.IntegerType
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.cdk.load.data.StringType
import io.airbyte.cdk.load.message.Meta
import io.airbyte.cdk.load.schema.model.ColumnSchema
import io.airbyte.cdk.load.schema.model.StreamTableSchema
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.schema.model.TableNames
import io.airbyte.cdk.load.toolkits.iceberg.parquet.SimpleTableIdGenerator
import io.airbyte.cdk.load.toolkits.iceberg.parquet.io.IcebergUtil
import io.airbyte.integrations.destination.s3_data_lake.spec.S3BucketConfiguration
import io.airbyte.integrations.destination.s3_data_lake.spec.S3BucketRegion
import io.airbyte.integrations.destination.s3_data_lake.spec.S3DataLakeConfiguration
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.InetSocketAddress
import org.apache.iceberg.CatalogProperties
import org.apache.iceberg.CatalogUtil
import org.apache.iceberg.FileFormat
import org.apache.iceberg.PartitionSpec
import org.apache.iceberg.Schema
import org.apache.iceberg.TableMetadata
import org.apache.iceberg.TableProperties
import org.apache.iceberg.aws.AwsClientProperties
import org.apache.iceberg.aws.s3.S3FileIO
import org.apache.iceberg.aws.s3.S3FileIOProperties
import org.apache.iceberg.catalog.Catalog
import org.apache.iceberg.catalog.TableIdentifier
import org.apache.iceberg.nessie.NessieCatalog
import org.apache.iceberg.rest.credentials.ImmutableCredential
import org.apache.iceberg.rest.responses.ConfigResponse
import org.apache.iceberg.rest.responses.ConfigResponseParser
import org.apache.iceberg.rest.responses.LoadTableResponse
import org.apache.iceberg.rest.responses.LoadTableResponseParser
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class S3DataLakeUtilTest {

    private lateinit var s3DataLakeUtil: S3DataLakeUtil
    private lateinit var icebergUtil: IcebergUtil
    private val tableIdGenerator = SimpleTableIdGenerator()

    private fun makeTableSchema(schema: ObjectType, importType: ImportType): StreamTableSchema {
        val inputSchema = schema.properties
        return StreamTableSchema(
            columnSchema =
                ColumnSchema(
                    inputSchema = inputSchema,
                    inputToFinalColumnNames = inputSchema.keys.associateWith { it },
                    finalSchema = mapOf(),
                ),
            importType = importType,
            tableNames = TableNames(finalTableName = TableName("namespace", "test")),
        )
    }

    private val emptyTableSchema =
        StreamTableSchema(
            columnSchema =
                ColumnSchema(
                    inputSchema = mapOf(),
                    inputToFinalColumnNames = mapOf(),
                    finalSchema = mapOf(),
                ),
            importType = Append,
            tableNames = TableNames(finalTableName = TableName("namespace", "test")),
        )

    @BeforeEach
    fun setup() {
        icebergUtil = IcebergUtil(tableIdGenerator, AirbyteValueCoercer())
        s3DataLakeUtil = S3DataLakeUtil(icebergUtil, assumeRoleCredentials = null)
    }

    @Test
    fun testCreateCatalog() {
        val catalogName = "test-catalog"
        val properties =
            mapOf(
                CatalogUtil.ICEBERG_CATALOG_TYPE to CatalogUtil.ICEBERG_CATALOG_TYPE_NESSIE,
                CatalogProperties.URI to "http://localhost:19120/api/v1",
                CatalogProperties.WAREHOUSE_LOCATION to "s3://test/",
            )
        val catalog = icebergUtil.createCatalog(catalogName = catalogName, properties = properties)
        Assertions.assertNotNull(catalog)
        Assertions.assertEquals(catalogName, catalog.name())
        Assertions.assertEquals(NessieCatalog::class.java, catalog.javaClass)
    }

    @Test
    fun testCloudRestCatalogUsesLocalFileIo() {
        val kmsKey = "alias/catalog-key"
        val overrides =
            mapOf(
                CatalogProperties.FILE_IO_IMPL to "unused",
                AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER to "unused",
                S3FileIOProperties.ACCESS_KEY_ID to "catalog-key",
                S3FileIOProperties.SECRET_ACCESS_KEY to "catalog-secret",
                S3FileIOProperties.ENDPOINT to "https://catalog.example.com",
                S3FileIOProperties.SESSION_TOKEN to "catalog-token",
                S3FileIOProperties.CLIENT_FACTORY to "unused",
                S3FileIOProperties.REMOTE_SIGNING_ENABLED to "true",
                S3FileIOProperties.SSE_TYPE to S3FileIOProperties.SSE_TYPE_KMS,
                S3FileIOProperties.SSE_KEY to kmsKey,
                "s3.canned-acl" to "private",
            )
        val tableLocation = "s3://test/namespace/table"
        val tableMetadata =
            TableMetadata.newTableMetadata(
                Schema(),
                PartitionSpec.unpartitioned(),
                tableLocation,
                emptyMap(),
            )
        val tableResponse =
            LoadTableResponse.builder()
                .withTableMetadata(tableMetadata)
                .addConfig(S3FileIOProperties.ENDPOINT, "https://table.example.com")
                .addConfig(S3FileIOProperties.ACL, "bucket-owner-full-control")
                .addConfig("s3.grant-read", "id=test-grantee")
                .addCredential(
                    ImmutableCredential.builder()
                        .prefix(tableLocation)
                        .config(
                            mapOf(
                                S3FileIOProperties.ACCESS_KEY_ID to "vended-key",
                                S3FileIOProperties.SECRET_ACCESS_KEY to "vended-secret",
                                S3FileIOProperties.SESSION_TOKEN to "vended-token",
                            ),
                        )
                        .build(),
                )
                .build()
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/v1/config") { exchange ->
            exchange.respondWithJson(
                ConfigResponseParser.toJson(
                    ConfigResponse.builder().withOverrides(overrides).build(),
                ),
            )
        }
        server.createContext("/v1/namespaces/namespace/tables/table") { exchange ->
            exchange.respondWithJson(LoadTableResponseParser.toJson(tableResponse))
        }
        server.start()
        try {
            val cloudUtil =
                S3DataLakeUtil(
                    icebergUtil,
                    assumeRoleCredentials = null,
                    featureFlags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
            val props =
                mapOf(
                    CatalogUtil.ICEBERG_CATALOG_TYPE to CatalogUtil.ICEBERG_CATALOG_TYPE_REST,
                    CatalogProperties.URI to "http://localhost:${server.address.port}",
                    AwsClientProperties.CLIENT_REGION to "us-east-1",
                    S3FileIOProperties.ACCESS_KEY_ID to "access-key",
                    S3FileIOProperties.SECRET_ACCESS_KEY to "secret-key",
                    S3FileIOProperties.ENDPOINT to "https://connector.example.com",
                )
            (cloudUtil.createCatalog("test-catalog", props) as PinnedS3RestCatalog).use { catalog ->
                Assertions.assertEquals("test-catalog", catalog.name())
                val io =
                    catalog.loadTable(TableIdentifier.of("namespace", "table")).io() as S3FileIO
                Assertions.assertEquals(
                    props.filterKeys {
                        it != CatalogProperties.URI && it != CatalogUtil.ICEBERG_CATALOG_TYPE
                    } +
                        mapOf(
                            S3FileIOProperties.SSE_TYPE to S3FileIOProperties.SSE_TYPE_KMS,
                            S3FileIOProperties.SSE_KEY to kmsKey,
                        ),
                    io.properties(),
                )
                Assertions.assertTrue(io.credentials().isEmpty())
            }
            assertThrows<ConfigErrorException> {
                cloudUtil.createCatalog(
                    "test-catalog",
                    props + (S3FileIOProperties.ACCESS_KEY_ID to " "),
                )
            }
        } finally {
            server.stop(0)
        }
    }

    private fun HttpExchange.respondWithJson(json: String) {
        val response = json.toByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(200, response.size.toLong())
        responseBody.use { it.write(response) }
    }

    @Test
    fun testSelfManagedRestCatalogUsesDefaultIcebergFactory() {
        val factory = mockk<IcebergUtil>()
        val props = mapOf(CatalogUtil.ICEBERG_CATALOG_TYPE to CatalogUtil.ICEBERG_CATALOG_TYPE_REST)
        val catalog = mockk<Catalog>()
        every { factory.createCatalog("test-catalog", props) } returns catalog

        val util = S3DataLakeUtil(factory, assumeRoleCredentials = null)
        Assertions.assertSame(catalog, util.createCatalog("test-catalog", props))
    }

    @Test
    fun testCreateTableWithMissingNamespace() {
        val streamDescriptor = DestinationStream.Descriptor("namespace", "name")
        val schema = Schema()
        val tableBuilder: Catalog.TableBuilder = mockk {
            every { withProperties(any()) } returns this
            every {
                withProperty(
                    TableProperties.DEFAULT_FILE_FORMAT,
                    FileFormat.PARQUET.name.lowercase(),
                )
            } returns this
            every { withSortOrder(any()) } returns this
            every { create() } returns mockk()
        }
        val catalog: NessieCatalog = mockk {
            every {
                buildTable(tableIdGenerator.toTableIdentifier(streamDescriptor), any())
            } returns tableBuilder
            every { createNamespace(any()) } returns Unit
            every { namespaceExists(any()) } returns false
            every { tableExists(tableIdGenerator.toTableIdentifier(streamDescriptor)) } returns
                false
        }
        s3DataLakeUtil.createNamespaceWithGlueHandling(streamDescriptor, catalog)
        val table =
            icebergUtil.createTable(
                streamDescriptor = streamDescriptor,
                catalog = catalog,
                schema = schema,
            )
        Assertions.assertNotNull(table)
        verify(exactly = 1) {
            catalog.createNamespace(
                tableIdGenerator.toTableIdentifier(streamDescriptor).namespace(),
            )
        }
        verify(exactly = 1) { tableBuilder.create() }
    }

    @Test
    fun testCreateTableWithExistingNamespace() {
        val streamDescriptor = DestinationStream.Descriptor("namespace", "name")
        val schema = Schema()
        val tableBuilder: Catalog.TableBuilder = mockk {
            every { withProperties(any()) } returns this
            every {
                withProperty(
                    TableProperties.DEFAULT_FILE_FORMAT,
                    FileFormat.PARQUET.name.lowercase(),
                )
            } returns this
            every { withSortOrder(any()) } returns this
            every { create() } returns mockk()
        }
        val catalog: NessieCatalog = mockk {
            every {
                buildTable(tableIdGenerator.toTableIdentifier(streamDescriptor), any())
            } returns tableBuilder
            every { namespaceExists(any()) } returns true
            every { tableExists(tableIdGenerator.toTableIdentifier(streamDescriptor)) } returns
                false
        }
        s3DataLakeUtil.createNamespaceWithGlueHandling(streamDescriptor, catalog)
        val table =
            icebergUtil.createTable(
                streamDescriptor = streamDescriptor,
                catalog = catalog,
                schema = schema,
            )
        Assertions.assertNotNull(table)
        verify(exactly = 0) {
            catalog.createNamespace(
                tableIdGenerator.toTableIdentifier(streamDescriptor).namespace(),
            )
        }
        verify(exactly = 1) { tableBuilder.create() }
    }

    @Test
    fun testLoadTable() {
        val streamDescriptor = DestinationStream.Descriptor("namespace", "name")
        val schema = Schema()
        val catalog: NessieCatalog = mockk {
            every { loadTable(tableIdGenerator.toTableIdentifier(streamDescriptor)) } returns
                mockk()
            every { namespaceExists(any()) } returns true
            every { tableExists(tableIdGenerator.toTableIdentifier(streamDescriptor)) } returns true
        }
        s3DataLakeUtil.createNamespaceWithGlueHandling(streamDescriptor, catalog)
        val table =
            icebergUtil.createTable(
                streamDescriptor = streamDescriptor,
                catalog = catalog,
                schema = schema,
            )
        Assertions.assertNotNull(table)
        verify(exactly = 0) {
            catalog.createNamespace(
                tableIdGenerator.toTableIdentifier(streamDescriptor).namespace(),
            )
        }
        verify(exactly = 1) {
            catalog.loadTable(tableIdGenerator.toTableIdentifier(streamDescriptor))
        }
    }

    @Test
    fun testCatalogProperties() {
        val awsAccessKey = "access-key"
        val awsSecretAccessKey = "secret-access-key"
        val nessieAccessToken = "nessie-access-token"
        val nessieServerUri = "http://localhost:8080"
        val warehouseLocation = "s3://test/"
        val s3BucketName = "test"
        val s3Endpoint = "http://localhost:9000"
        val databaseName = ""
        val awsAccessKeyConfiguration =
            AWSAccessKeyConfiguration(
                accessKeyId = awsAccessKey,
                secretAccessKey = awsSecretAccessKey,
            )
        val s3BucketConfiguration =
            S3BucketConfiguration(
                s3BucketName = s3BucketName,
                s3BucketRegion = S3BucketRegion.`us-east-1`.region,
                s3Endpoint = s3Endpoint,
            )
        val icebergCatalogConfiguration =
            IcebergCatalogConfiguration(
                warehouseLocation,
                "main",
                NessieCatalogConfiguration(nessieServerUri, nessieAccessToken, databaseName),
            )
        val configuration =
            S3DataLakeConfiguration(
                awsAccessKeyConfiguration = awsAccessKeyConfiguration,
                icebergCatalogConfiguration = icebergCatalogConfiguration,
                s3BucketConfiguration = s3BucketConfiguration,
                flushBatchSizeMb = null,
            )
        val catalogProperties = s3DataLakeUtil.toCatalogProperties(config = configuration)
        Assertions.assertEquals(
            CatalogUtil.ICEBERG_CATALOG_TYPE_NESSIE,
            catalogProperties[CatalogUtil.ICEBERG_CATALOG_TYPE],
        )
        Assertions.assertEquals(nessieServerUri, catalogProperties[CatalogProperties.URI])
        Assertions.assertEquals(
            warehouseLocation,
            catalogProperties[CatalogProperties.WAREHOUSE_LOCATION],
        )
        Assertions.assertEquals(
            S3FileIO::class.java.name,
            catalogProperties[CatalogProperties.FILE_IO_IMPL],
        )
        Assertions.assertEquals("main", catalogProperties["nessie.ref"])
        Assertions.assertEquals(awsAccessKey, catalogProperties["s3.access-key-id"])
        Assertions.assertEquals(awsSecretAccessKey, catalogProperties["s3.secret-access-key"])
        Assertions.assertEquals(s3Endpoint, catalogProperties["s3.endpoint"])
        Assertions.assertEquals("true", catalogProperties["s3.path-style-access"])
        Assertions.assertEquals("BEARER", catalogProperties["nessie.authentication.type"])
        Assertions.assertEquals(nessieAccessToken, catalogProperties["nessie.authentication.token"])
    }

    @Test
    fun `constructGenerationIdSuffix constructs valid suffix`() {
        val stream = mockk<DestinationStream>()
        every { stream.generationId } returns 42
        val expectedSuffix = "ab-generation-id-42-e"
        val result = icebergUtil.constructGenerationIdSuffix(stream)
        Assertions.assertEquals(expectedSuffix, result)
    }

    @Test
    fun `constructGenerationIdSuffix throws exception for negative generationId`() {
        val stream = mockk<DestinationStream>()
        every { stream.generationId } returns -1
        val exception =
            assertThrows<IllegalArgumentException> {
                icebergUtil.constructGenerationIdSuffix(stream)
            }
        Assertions.assertEquals(
            "GenerationId must be non-negative. Provided: ${stream.generationId}",
            exception.message,
        )
    }

    @Test
    fun testConversionToIcebergSchemaWithMetadataAndPrimaryKey() {
        val primaryKeys = listOf("id")
        val objectSchema =
            ObjectType(
                linkedMapOf(
                    "id" to FieldType(IntegerType, nullable = false),
                    "name" to FieldType(StringType, nullable = true),
                ),
            )
        val stream =
            DestinationStream(
                generationId = 1,
                minimumGenerationId = 1,
                syncId = 1,
                unmappedNamespace = "namespace",
                unmappedName = "name",
                namespaceMapper =
                    NamespaceMapper(namespaceDefinitionType = NamespaceDefinitionType.SOURCE),
                tableSchema =
                    makeTableSchema(
                        objectSchema,
                        Dedupe(primaryKey = listOf(primaryKeys), cursor = primaryKeys),
                    ),
            )
        val schema = icebergUtil.toIcebergSchema(stream = stream)
        Assertions.assertEquals(primaryKeys.toSet(), schema.identifierFieldNames())
        Assertions.assertEquals(6, schema.columns().size)
        Assertions.assertNotNull(schema.findField("id"))
        Assertions.assertNotNull(schema.findField("name"))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_RAW_ID))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_EXTRACTED_AT))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_META))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_GENERATION_ID))
    }

    // Helper function to create test configuration
    private fun createGlueTestConfiguration(
        roleArn: String? = null,
        accessKeyId: String? = "access-key",
        secretAccessKey: String? = "secret-access-key",
    ): S3DataLakeConfiguration {
        return S3DataLakeConfiguration(
            awsAccessKeyConfiguration =
                AWSAccessKeyConfiguration(
                    accessKeyId = accessKeyId,
                    secretAccessKey = secretAccessKey,
                ),
            s3BucketConfiguration =
                S3BucketConfiguration(
                    s3BucketName = "test",
                    s3BucketRegion = S3BucketRegion.`us-east-1`.region,
                    s3Endpoint = null,
                ),
            icebergCatalogConfiguration =
                IcebergCatalogConfiguration(
                    warehouseLocation = "s3://test/",
                    mainBranchName = "main",
                    catalogConfiguration =
                        GlueCatalogConfiguration(
                            glueId = "123456789012",
                            awsArnRoleConfiguration = AWSArnRoleConfiguration(roleArn = roleArn),
                            databaseName = "test_db",
                        ),
                ),
            flushBatchSizeMb = null,
        )
    }

    @Test
    fun `testGlueCatalogPropertiesWithEmptyRoleArn`() {
        // Empty string role_arn should be treated as null and use key-based authentication
        val config = createGlueTestConfiguration(roleArn = "")
        val catalogProperties = s3DataLakeUtil.toCatalogProperties(config)

        // Verify it uses static credentials mode, not assume role mode
        Assertions.assertEquals(
            CatalogUtil.ICEBERG_CATALOG_TYPE_GLUE,
            catalogProperties[CatalogUtil.ICEBERG_CATALOG_TYPE],
        )
        Assertions.assertEquals(
            "s3://test/",
            catalogProperties[CatalogProperties.WAREHOUSE_LOCATION],
        )
        Assertions.assertEquals("access-key", catalogProperties["s3.access-key-id"])
        Assertions.assertEquals("secret-access-key", catalogProperties["s3.secret-access-key"])
        Assertions.assertEquals(
            "aws-creds-static-creds",
            catalogProperties["client.credentials-provider.aws-creds-mode"],
        )
        Assertions.assertEquals(
            "access-key",
            catalogProperties["client.credentials-provider.access-key-id"],
        )
        Assertions.assertEquals(
            "secret-access-key",
            catalogProperties["client.credentials-provider.secret-access-key"],
        )
    }

    @Test
    fun `testGlueCatalogPropertiesWithNullRoleArn`() {
        // Null role_arn should use key-based authentication
        val config = createGlueTestConfiguration(roleArn = null)
        val catalogProperties = s3DataLakeUtil.toCatalogProperties(config)

        // Verify it uses static credentials mode
        Assertions.assertEquals(
            CatalogUtil.ICEBERG_CATALOG_TYPE_GLUE,
            catalogProperties[CatalogUtil.ICEBERG_CATALOG_TYPE],
        )
        Assertions.assertEquals(
            "s3://test/",
            catalogProperties[CatalogProperties.WAREHOUSE_LOCATION],
        )
        Assertions.assertEquals("access-key", catalogProperties["s3.access-key-id"])
        Assertions.assertEquals("secret-access-key", catalogProperties["s3.secret-access-key"])
        Assertions.assertEquals(
            "aws-creds-static-creds",
            catalogProperties["client.credentials-provider.aws-creds-mode"],
        )
    }

    @Test
    fun `a Glue catalog without a key pair selects the default credential chain`() {
        listOf<Pair<String?, String?>>(
                null to null,
                "access-key" to null,
                null to "secret-key",
                "" to "secret-key",
                "access-key" to " ",
            )
            .forEach { (accessKeyId, secretAccessKey) ->
                val config =
                    createGlueTestConfiguration(
                        roleArn = null,
                        accessKeyId = accessKeyId,
                        secretAccessKey = secretAccessKey,
                    )

                val catalogProperties = s3DataLakeUtil.toCatalogProperties(config)

                Assertions.assertEquals(
                    "aws-creds-default-chain",
                    catalogProperties["client.credentials-provider.aws-creds-mode"],
                )
                Assertions.assertNull(catalogProperties["s3.access-key-id"])
                Assertions.assertNull(catalogProperties["s3.secret-access-key"])
                Assertions.assertNull(
                    catalogProperties["client.credentials-provider.access-key-id"],
                )
                Assertions.assertNull(
                    catalogProperties["client.credentials-provider.secret-access-key"],
                )
            }
    }

    @Test
    fun `testGlueCatalogPropertiesWithRoleArnAndSystemCredentials`() {
        // When a role ARN is configured and the deployment injects system-provided
        // assume-role credentials, the resulting Iceberg property map carries the
        // static keys + external id that GlueCredentialsProvider needs to bootstrap
        // the STS client.
        val s3DataLakeUtilWithCreds =
            S3DataLakeUtil(
                icebergUtil,
                assumeRoleCredentials =
                    AwsAssumeRoleCredentials(
                        accessKey = "system-access-key",
                        secretKey = "system-secret-key",
                        externalId = "system-external-id",
                    ),
                featureFlags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
            )
        val config = createGlueTestConfiguration(roleArn = "arn:aws:iam::123456789012:role/test")
        val catalogProperties = s3DataLakeUtilWithCreds.toCatalogProperties(config)

        Assertions.assertEquals(
            "aws-creds-assume-role",
            catalogProperties["client.credentials-provider.aws-creds-mode"],
        )
        Assertions.assertEquals(
            "system-access-key",
            catalogProperties["client.credentials-provider.access-key-id"],
        )
        Assertions.assertEquals(
            "system-secret-key",
            catalogProperties["client.credentials-provider.secret-access-key"],
        )
        Assertions.assertEquals(
            "system-external-id",
            catalogProperties["client.credentials-provider.external-id"],
        )
        Assertions.assertEquals(
            "arn:aws:iam::123456789012:role/test",
            catalogProperties["client.credentials-provider.role-arn"],
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "accessKey", "secretKey", "externalId"])
    fun `Cloud Glue role requires complete platform credentials`(missing: String) {
        val credentials =
            if (missing == "missing") null
            else
                AwsAssumeRoleCredentials(
                    accessKey = if (missing == "accessKey") " " else "system-access-key",
                    secretKey = if (missing == "secretKey") " " else "system-secret-key",
                    externalId = if (missing == "externalId") " " else "system-external-id",
                )
        val util =
            S3DataLakeUtil(icebergUtil, credentials, setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
        val config = createGlueTestConfiguration(roleArn = "arn:aws:iam::123456789012:role/test")

        assertThrows<ConfigErrorException> { util.toCatalogProperties(config) }
    }

    @Test
    fun `testGlueCatalogPropertiesWithRoleArnAndNoSystemCredentials`() {
        // When a role ARN is configured but the deployment does NOT inject
        // assume-role credentials (e.g. OSS / privatelink running with IRSA),
        // the role-arn / region entries must still be emitted so we land in the
        // ASSUME_ROLE branch of GlueCredentialsProvider, but the static-key and
        // external-id entries must be absent so the provider falls through to
        // the default credentials chain instead of NPEing on null keys.
        val config = createGlueTestConfiguration(roleArn = "arn:aws:iam::123456789012:role/test")
        val catalogProperties = s3DataLakeUtil.toCatalogProperties(config)

        Assertions.assertEquals(
            "aws-creds-assume-role",
            catalogProperties["client.credentials-provider.aws-creds-mode"],
        )
        Assertions.assertEquals(
            "arn:aws:iam::123456789012:role/test",
            catalogProperties["client.credentials-provider.role-arn"],
        )
        Assertions.assertEquals(
            S3BucketRegion.`us-east-1`.region,
            catalogProperties["client.credentials-provider.region"],
        )
        Assertions.assertFalse(
            catalogProperties.containsKey("client.credentials-provider.access-key-id"),
        )
        Assertions.assertFalse(
            catalogProperties.containsKey("client.credentials-provider.secret-access-key"),
        )
        Assertions.assertFalse(
            catalogProperties.containsKey("client.credentials-provider.external-id"),
        )
    }

    @Test
    fun testConversionToIcebergSchemaWithMetadataAndWithoutPrimaryKey() {
        val objectSchema =
            ObjectType(
                linkedMapOf(
                    "id" to FieldType(IntegerType, nullable = true),
                    "name" to FieldType(StringType, nullable = true),
                ),
            )
        val stream =
            DestinationStream(
                generationId = 1,
                minimumGenerationId = 1,
                syncId = 1,
                unmappedNamespace = "namespace",
                unmappedName = "name",
                namespaceMapper =
                    NamespaceMapper(namespaceDefinitionType = NamespaceDefinitionType.SOURCE),
                tableSchema = makeTableSchema(objectSchema, Append),
            )
        val schema = icebergUtil.toIcebergSchema(stream = stream)
        Assertions.assertEquals(emptySet<String>(), schema.identifierFieldNames())
        Assertions.assertEquals(6, schema.columns().size)
        Assertions.assertNotNull(schema.findField("id"))
        Assertions.assertNotNull(schema.findField("name"))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_RAW_ID))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_EXTRACTED_AT))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_META))
        Assertions.assertNotNull(schema.findField(Meta.Companion.COLUMN_NAME_AB_GENERATION_ID))
    }
}
