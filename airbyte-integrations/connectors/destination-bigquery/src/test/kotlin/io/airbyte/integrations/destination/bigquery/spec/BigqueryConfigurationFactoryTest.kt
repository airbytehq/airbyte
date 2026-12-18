/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.spec

import com.fasterxml.jackson.databind.JsonNode
import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.gcs.GcsHmacKeyConfiguration
import io.airbyte.cdk.load.file.gcs.GcsClient
import io.airbyte.cdk.load.file.gcs.GcsS3Client
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.integrations.destination.bigquery.BigqueryBeansFactory
import io.airbyte.integrations.destination.bigquery.GOOGLE_CREDENTIALS_STATIC_MOCK
import io.airbyte.integrations.destination.bigquery.additionalMicronautEnvs
import io.airbyte.integrations.destination.bigquery.write.bulk_loader.BigqueryAdcGcsClient
import io.micronaut.context.ApplicationContext
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@ResourceLock(GOOGLE_CREDENTIALS_STATIC_MOCK)
class BigqueryConfigurationFactoryTest {
    private val cloud = BigqueryConfigurationFactory(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
    private val selfManaged = BigqueryConfigurationFactory(emptySet())

    @BeforeEach
    fun setUp() {
        mockkStatic(GoogleCredentials::class)
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(GoogleCredentials::class)
    }

    @Test
    fun `on Airbyte Cloud a config without a service account key is rejected`() {
        val e = assertThrows<ConfigErrorException> { cloud.make(spec(credentialsJson = null)) }

        assertEquals(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE, e.message)
        verify(exactly = 0) { GoogleCredentials.getApplicationDefault() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\n\t"])
    fun `on Airbyte Cloud a config with a blank service account key is rejected`(blank: String) {
        val e = assertThrows<ConfigErrorException> { cloud.make(spec(credentialsJson = blank)) }

        assertEquals(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE, e.message)
        verify(exactly = 0) { GoogleCredentials.getApplicationDefault() }
    }

    @Test
    fun `on Airbyte Cloud a config with a service account key is accepted`() {
        val config = cloud.make(spec(credentialsJson = SERVICE_ACCOUNT_KEY))

        assertEquals(SERVICE_ACCOUNT_KEY, config.credentialsJson)
    }

    @Test
    fun `a self-managed deployment without a key uses the application default credentials`() {
        val applicationDefault = GoogleCredentials.create(AccessToken("token", null))
        every { GoogleCredentials.getApplicationDefault() } returns applicationDefault

        val config = selfManaged.make(spec(credentialsJson = null))
        val bigquery = BigqueryBeansFactory().getBigqueryClient(config)

        assertNull(config.credentialsJson)
        assertSame(applicationDefault, bigquery.options.credentials)
    }

    @Test
    fun `the factory without feature flags accepts a config without a key`() {
        val config = BigqueryConfigurationFactory().make(spec(credentialsJson = null))

        assertNull(config.credentialsJson)
    }

    @Test
    fun `keyless staging uses ADC without a JSON key or HMAC keys`() {
        val adc = GoogleCredentials.create(AccessToken("token", null))
        every { GoogleCredentials.getApplicationDefault() } returns adc

        val config =
            selfManaged.make(
                spec(null, """{"credential_type":"APPLICATION_DEFAULT_CREDENTIALS"}"""),
            )
        val staging = assertInstanceOf(GcsStagingConfiguration::class.java, config.loadingMethod)
        assertEquals(true, staging.useApplicationDefaultCredentials)
        assertEquals("prefix/subdir", staging.gcsClientConfig.path)
        assertNull(config.credentialsJson)
        assertGcsClient(config, BigqueryAdcGcsClient::class.java)
        verify(atLeast = 1) { GoogleCredentials.getApplicationDefault() }
    }

    @Test
    fun `HMAC staging keeps its credentials and uses the existing client`() {
        val config =
            cloud.make(
                spec(
                    SERVICE_ACCOUNT_KEY,
                    """{"credential_type":"HMAC_KEY","hmac_key_access_id":"access","hmac_key_secret":"secret"}""",
                ),
            )
        val staging = assertInstanceOf(GcsStagingConfiguration::class.java, config.loadingMethod)
        assertEquals(false, staging.useApplicationDefaultCredentials)
        assertEquals(
            GcsHmacKeyConfiguration("access", "secret"),
            staging.gcsClientConfig.credential,
        )
        assertGcsClient(config, GcsS3Client::class.java)
        verify(exactly = 0) { GoogleCredentials.getApplicationDefault() }
    }

    @Test
    fun `omitting the staging credential keeps HMAC as the default`() {
        val config = selfManaged.make(spec(null, staging = true))
        val staging = assertInstanceOf(GcsStagingConfiguration::class.java, config.loadingMethod)
        assertEquals(false, staging.useApplicationDefaultCredentials)
        assertInstanceOf(GcsHmacKeyConfiguration::class.java, staging.gcsClientConfig.credential)
    }

    @Test
    fun `selecting keyless staging does not bypass the cloud JSON key requirement`() {
        val e =
            assertThrows<ConfigErrorException> {
                cloud.make(spec(null, """{"credential_type":"APPLICATION_DEFAULT_CREDENTIALS"}"""))
            }
        assertEquals(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE, e.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\n\t"])
    fun `outside Airbyte-hosted data planes a blank key uses ADC for BigQuery and GCS`(
        blank: String,
    ) {
        val adc = GoogleCredentials.create(AccessToken("token", null))
        every { GoogleCredentials.getApplicationDefault() } returns adc
        val config =
            selfManaged.make(
                spec(blank, """{"credential_type":"APPLICATION_DEFAULT_CREDENTIALS"}"""),
            )

        assertNull(config.credentialsJson)
        assertSame(adc, BigqueryBeansFactory().getBigqueryClient(config).options.credentials)
        assertGcsClient(config, BigqueryAdcGcsClient::class.java)
    }

    @Test
    fun `cloud staging cannot use the platform workload identity even with a JSON key`() {
        val e =
            assertThrows<ConfigErrorException> {
                cloud.make(
                    spec(
                        SERVICE_ACCOUNT_KEY,
                        """{"credential_type":"APPLICATION_DEFAULT_CREDENTIALS"}""",
                    ),
                )
            }
        assertEquals(
            "Select HMAC Key for GCS staging on Airbyte Cloud. Keyless authentication is only available on self-managed deployments.",
            e.message,
        )
        verify(exactly = 0) { GoogleCredentials.getApplicationDefault() }
    }

    @Test
    fun `Cloud accepts a nested service account key and still parses a legacy JSON object`() {
        val nested =
            spec(
                null,
                authentication =
                    """{"auth_type":"SERVICE_ACCOUNT_KEY","credentials_json":$SERVICE_ACCOUNT_KEY}""",
            )
        assertEquals(
            Jsons.readTree(SERVICE_ACCOUNT_KEY),
            Jsons.readTree(cloud.make(nested).credentialsJson!!),
        )
        val legacy = spec(SERVICE_ACCOUNT_KEY, legacyKeyAsObject = true)
        assertEquals(
            Jsons.readTree(SERVICE_ACCOUNT_KEY),
            Jsons.readTree(cloud.make(legacy).credentialsJson!!),
        )
    }

    @Test
    fun `the explicit default choice takes precedence over a legacy key but is rejected on Cloud`() {
        val podIdentity =
            spec(
                SERVICE_ACCOUNT_KEY,
                authentication = """{"auth_type":"APPLICATION_DEFAULT_CREDENTIALS"}""",
            )
        assertNull(selfManaged.make(podIdentity).credentialsJson)
        val error = assertThrows<ConfigErrorException> { cloud.make(podIdentity) }
        assertEquals(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE, error.message)
        verify(exactly = 0) { GoogleCredentials.getApplicationDefault() }
    }

    @Test
    fun `an explicitly selected blank service account key does not fall back to ADC`() {
        val blank =
            spec(
                null,
                authentication = """{"auth_type":"SERVICE_ACCOUNT_KEY","credentials_json":" "}""",
            )
        assertThrows<ConfigErrorException> { selfManaged.make(blank) }
        val error = assertThrows<ConfigErrorException> { cloud.make(blank) }
        assertEquals(SERVICE_ACCOUNT_KEY_REQUIRED_MESSAGE, error.message)
    }

    private fun assertGcsClient(config: BigqueryConfiguration, expected: Class<out GcsClient>) {
        ApplicationContext.builder()
            .deduceEnvironment(false)
            .environments(*additionalMicronautEnvs.toTypedArray())
            .build()
            .use { context ->
                context.registerSingleton(BigqueryConfiguration::class.java, config)
                context.start()
                assertInstanceOf(expected, context.getBean(GcsClient::class.java))
            }
    }

    private fun spec(
        credentialsJson: String?,
        credential: String? = null,
        staging: Boolean = credential != null,
        authentication: String? = null,
        legacyKeyAsObject: Boolean = false,
    ): BigquerySpecification {
        val json =
            Jsons.createObjectNode().apply {
                put("project_id", "project")
                put("dataset_location", "US")
                put("dataset_id", "dataset")
                if (staging) {
                    putObject("loading_method").apply {
                        put("method", "GCS Staging")
                        put("gcs_bucket_name", "bucket")
                        put("gcs_bucket_path", "prefix/subdir")
                        if (credential != null) {
                            set<JsonNode>("credential", Jsons.readTree(credential))
                        }
                    }
                }
                if (credentialsJson != null) {
                    if (legacyKeyAsObject) {
                        set<JsonNode>("credentials_json", Jsons.readTree(credentialsJson))
                    } else {
                        put("credentials_json", credentialsJson)
                    }
                }
                if (authentication != null) {
                    set<JsonNode>("authentication", Jsons.readTree(authentication))
                }
            }
        return Jsons.treeToValue(json, BigquerySpecification::class.java)
    }

    companion object {
        private const val SERVICE_ACCOUNT_KEY = """{"type": "service_account"}"""
    }
}
