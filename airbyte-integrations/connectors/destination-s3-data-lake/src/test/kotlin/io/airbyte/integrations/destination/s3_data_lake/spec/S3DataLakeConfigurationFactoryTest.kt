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

        assertEquals(GLUE_CREDENTIALS_REQUIRED_MESSAGE, e.message)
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
    }

    @Test
    fun `on Airbyte Cloud the check applies to the Glue catalog only`() {
        val config = cloud.make(spec(null, null, NESSIE_CATALOG))

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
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
        assertEquals(GLUE_CREDENTIALS_REQUIRED_MESSAGE, configError.message)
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

    private fun spec(accessKeyId: String?, secretAccessKey: String?, catalog: String) =
        Jsons.readValue(
            configJson(accessKeyId, secretAccessKey, catalog),
            S3DataLakeSpecification::class.java,
        )

    private fun configJson(accessKeyId: String?, secretAccessKey: String?, catalog: String) =
        Jsons.createObjectNode()
            .apply {
                accessKeyId?.let { put("access_key_id", it) }
                secretAccessKey?.let { put("secret_access_key", it) }
                put("s3_bucket_name", "bucket")
                put("s3_bucket_region", "us-east-1")
                put("warehouse_location", "s3://bucket/warehouse")
                put("main_branch_name", "main")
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
        private const val NESSIE_CATALOG =
            """{"catalog_type": "NESSIE", "server_uri": "http://localhost:19120/api/v1", "namespace": "default"}"""
    }
}
