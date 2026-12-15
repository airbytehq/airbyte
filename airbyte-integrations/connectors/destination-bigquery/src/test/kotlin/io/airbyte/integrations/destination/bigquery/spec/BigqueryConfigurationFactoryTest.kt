/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.spec

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.integrations.destination.bigquery.BigqueryBeansFactory
import io.airbyte.integrations.destination.bigquery.GOOGLE_CREDENTIALS_STATIC_MOCK
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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

    private fun spec(credentialsJson: String?): BigquerySpecification {
        val json =
            Jsons.createObjectNode().apply {
                put("project_id", "project")
                put("dataset_location", "US")
                put("dataset_id", "dataset")
                if (credentialsJson != null) {
                    put("credentials_json", credentialsJson)
                }
            }
        return Jsons.treeToValue(json, BigquerySpecification::class.java)
    }

    companion object {
        private const val SERVICE_ACCOUNT_KEY = """{"type": "service_account"}"""
    }
}
