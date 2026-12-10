/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.spec

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.AIRBYTE_CLOUD_ENV
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationConfiguration
import io.airbyte.cdk.load.command.aws.AwsToolkitConstants
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogConfiguration
import io.airbyte.cdk.load.util.Jsons
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.Environment
import kotlin.test.assertIs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class S3DataLakeConfigurationFactoryTest {
    private val cloud = S3DataLakeConfigurationFactory(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
    private val selfManaged = S3DataLakeConfigurationFactory(emptySet())

    @ParameterizedTest(name = "access key [{0}], secret key [{1}], role [{2}]")
    @CsvSource(
        // An empty cell is a field that the config leaves out; '' is an empty string.
        ",,",
        "access-key,,",
        ",secret-key,",
        "'',secret-key,",
        "access-key,' ',",
        ",,''",
        ",,' '",
    )
    fun `on Airbyte Cloud a Glue catalog without a key pair or a role is rejected`(
        accessKeyId: String?,
        secretAccessKey: String?,
        roleArn: String?,
    ) {
        val e =
            assertThrows<ConfigErrorException> {
                cloud.make(glueSpec(accessKeyId, secretAccessKey, roleArn))
            }

        assertEquals(CLOUD_CREDENTIALS_REQUIRED_MESSAGE, e.message)
    }

    @Test
    fun `on Airbyte Cloud a Glue catalog with a key pair is accepted`() {
        val config = cloud.make(glueSpec("access-key", "secret-key", roleArn = null))

        assertEquals("access-key", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret-key", config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @Test
    fun `on Airbyte Cloud a Glue catalog with a role is accepted`() {
        val config = cloud.make(glueSpec(null, null, roleArn = ROLE_ARN))

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals(ROLE_ARN, config.roleArn)
    }

    @Test
    fun `legacy Glue role takes precedence over a legacy key pair`() {
        val config = cloud.make(glueSpec("access-key", "secret-key", ROLE_ARN))

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals(ROLE_ARN, config.roleArn)
    }

    @Test
    fun `a legacy Nessie config with both keys still works`() {
        val config = cloud.make(spec("access-key", "secret-key", NESSIE_CATALOG))
        assertEquals("access-key", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret-key", config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @Test
    fun `an explicit key pair overrides the legacy Glue role`() {
        val config = cloud.make(spec(null, null, glueCatalog(ROLE_ARN), ACCESS_KEY_AUTH))
        assertEquals("new-access-key", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("new-secret-key", config.awsAccessKeyConfiguration.secretAccessKey)
        assertNull(config.roleArn)
    }

    @Test
    fun `an explicit role overrides legacy keys`() {
        val config = cloud.make(spec("access-key", "secret-key", glueCatalog(null), IAM_ROLE_AUTH))
        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals(ROLE_ARN, config.roleArn)
    }

    @Test
    fun `an explicit default ignores legacy credentials on OSS and is rejected on Cloud`() {
        val spec = spec("access-key", "secret-key", glueCatalog(ROLE_ARN), DEFAULT_AUTH)
        val config = selfManaged.make(spec)
        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.roleArn)
        assertEquals(
            CLOUD_CREDENTIALS_REQUIRED_MESSAGE,
            assertThrows<ConfigErrorException> { cloud.make(spec) }.message,
        )
    }

    @Test
    fun `an incomplete explicit key pair is not filled from legacy keys`() {
        val spec =
            spec(
                "access-key",
                "secret-key",
                glueCatalog(null),
                """{"authentication_type": "access_key", "access_key_id": "new-key", "secret_access_key": " "}""",
            )
        assertThrows<ConfigErrorException> { selfManaged.make(spec) }
    }

    @Test
    fun `a blank explicit role does not fall back to the legacy role`() {
        val spec =
            spec(
                null,
                null,
                glueCatalog(ROLE_ARN),
                """{"authentication_type": "iam_role", "role_arn": ""}""",
            )
        assertThrows<ConfigErrorException> { selfManaged.make(spec) }
    }

    @Test
    fun `Nessie accepts the new access keys but not a role or default credentials`() {
        val config = cloud.make(spec(null, null, NESSIE_CATALOG, ACCESS_KEY_AUTH))
        assertEquals("new-access-key", config.awsAccessKeyConfiguration.accessKeyId)
        for (factory in listOf(cloud, selfManaged)) {
            for (auth in listOf(IAM_ROLE_AUTH, DEFAULT_AUTH)) {
                val e =
                    assertThrows<ConfigErrorException> {
                        factory.make(spec("access-key", "secret-key", NESSIE_CATALOG, auth))
                    }
                assertEquals(
                    "The NESSIE catalog requires AWS access keys for S3. " +
                        "In AWS Authentication, select Access Key and enter both keys.",
                    e.message,
                )
            }
        }
    }

    @Test
    fun `the default branch is main and an existing custom branch is preserved`() {
        val newConfig = cloud.make(spec(null, null, NESSIE_CATALOG, ACCESS_KEY_AUTH))
        val legacyConfig =
            cloud.make(spec("key", "secret", NESSIE_CATALOG, branch = "custom-branch"))
        assertEquals("main", newConfig.icebergCatalogConfiguration.mainBranchName)
        assertEquals("custom-branch", legacyConfig.icebergCatalogConfiguration.mainBranchName)
    }

    @Test
    fun `a self-managed deployment accepts a Glue catalog without a key pair or a role`() {
        val config = selfManaged.make(glueSpec(null, null, roleArn = null))

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
    }

    @Test
    fun `the factory without feature flags accepts a Glue catalog without a key pair or a role`() {
        val config = S3DataLakeConfigurationFactory().make(glueSpec(null, null, roleArn = null))

        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @Test
    fun `the connector on Airbyte Cloud rejects the config before any other bean is built`() {
        val e =
            assertThrows<Exception> {
                context(AIRBYTE_CLOUD_ENV).use { it.getBean(DestinationConfiguration::class.java) }
            }

        val causes = generateSequence<Throwable>(e) { it.cause }.toList()
        val configError = causes.filterIsInstance<ConfigErrorException>().first()
        assertEquals(CLOUD_CREDENTIALS_REQUIRED_MESSAGE, configError.message)
    }

    @Test
    fun `the self-managed connector builds the same config`() {
        context().use {
            assertIs<S3DataLakeConfiguration>(it.getBean(DestinationConfiguration::class.java))
        }
    }

    private fun context(vararg extraEnvironments: String): ApplicationContext =
        ApplicationContext.run(
            mapOf(
                "airbyte.connector.operation" to "check",
                "airbyte.connector.config.json" to configJson(null, null, glueCatalog(null)),
            ),
            Environment.TEST,
            AwsToolkitConstants.MICRONAUT_ENVIRONMENT,
            *extraEnvironments,
        )

    private fun glueSpec(accessKeyId: String?, secretAccessKey: String?, roleArn: String?) =
        spec(accessKeyId, secretAccessKey, glueCatalog(roleArn))

    private val S3DataLakeConfiguration.roleArn: String?
        get() =
            (icebergCatalogConfiguration.catalogConfiguration as GlueCatalogConfiguration)
                .awsArnRoleConfiguration
                .roleArn

    private fun spec(
        accessKeyId: String?,
        secretAccessKey: String?,
        catalog: String,
        auth: String? = null,
        branch: String? = null,
    ) =
        Jsons.readValue(
            configJson(accessKeyId, secretAccessKey, catalog, auth, branch),
            S3DataLakeSpecificationOss::class.java,
        )

    private fun configJson(
        accessKeyId: String?,
        secretAccessKey: String?,
        catalog: String,
        auth: String? = null,
        branch: String? = null,
    ) =
        Jsons.createObjectNode()
            .apply {
                accessKeyId?.let { put("access_key_id", it) }
                secretAccessKey?.let { put("secret_access_key", it) }
                put("s3_bucket_name", "bucket")
                put("s3_bucket_region", "us-east-1")
                put("warehouse_location", "s3://bucket/warehouse")
                branch?.let { put("main_branch_name", it) }
                auth?.let { set<JsonNode>("aws_authentication", Jsons.readTree(it)) }
                set<JsonNode>("catalog_type", Jsons.readTree(catalog))
            }
            .toString()

    private fun glueCatalog(roleArn: String?) =
        Jsons.createObjectNode()
            .apply {
                put("catalog_type", "GLUE")
                put("glue_id", "123456789012")
                put("database_name", "default_db")
                roleArn?.let { put("role_arn", it) }
            }
            .toString()

    companion object {
        private const val ROLE_ARN = "arn:aws:iam::123456789012:role/writer"
        private const val ACCESS_KEY_AUTH =
            """{"authentication_type": "access_key", "access_key_id": "new-access-key", "secret_access_key": "new-secret-key"}"""
        private const val IAM_ROLE_AUTH =
            """{"authentication_type": "iam_role", "role_arn": "$ROLE_ARN"}"""
        private const val DEFAULT_AUTH = """{"authentication_type": "default"}"""
        private const val NESSIE_CATALOG =
            """{"catalog_type": "NESSIE", "server_uri": "http://localhost:19120/api/v1", "namespace": "default"}"""
    }
}
