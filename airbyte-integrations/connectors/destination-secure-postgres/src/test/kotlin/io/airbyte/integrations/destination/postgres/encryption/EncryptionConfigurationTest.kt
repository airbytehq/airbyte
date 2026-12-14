/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.integrations.destination.postgres.check.PostgresOssChecker
import io.airbyte.integrations.destination.postgres.client.PostgresAirbyteClient
import io.airbyte.integrations.destination.postgres.spec.PostgresConfigurationFactory
import io.airbyte.integrations.destination.postgres.spec.PostgresSpecificationOss
import io.airbyte.integrations.destination.postgres.write.PostgresWriter
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EncryptionConfigurationTest {
    private val json =
        """{
      "host":"localhost","database":"test","username":"test",
      "encryption":{
        "enabled":true,"config_version":2,"dataset_id":"dataset-v1","profile_id":"gcp-v1",
        "strict_policy":true,"null_handling":"preserve_sql_null",
        "policies":[{"namespace":null,"stream":"users","stream_id":"users-v1",
          "fields":[{"path":"/email","field_id":"email-v1","storage":"bytea"}]}]
      }
    }"""

    @Test
    fun `snake case config deserializes to runtime configuration`() {
        val spec = Jsons.readValue(json, PostgresSpecificationOss::class.java)
        val config = PostgresConfigurationFactory().makeWithoutExceptionHandling(spec)
        assertTrue(config.encryption!!.enabled)
        assertEquals("gcp-v1", config.encryption.profileId)
        assertEquals("email-v1", config.encryption.policies.single().fields.single().fieldId)
        assertNull(config.encryption.policies.single().namespace)
        assertEquals(
            StorageEncoding.BYTEA,
            config.encryption.policies.single().fields.single().storage,
        )
    }

    @Test
    fun `invalid config is rejected during configuration construction`() {
        val spec =
            Jsons.readValue(
                json.replace("\"config_version\":2", "\"config_version\":99"),
                PostgresSpecificationOss::class.java,
            )
        assertThrows<ConfigErrorException> {
            PostgresConfigurationFactory().makeWithoutExceptionHandling(spec)
        }
    }

    @Test
    fun `rejects obsolete or unknown encryption config names`() {
        assertThrows<Exception> {
            Jsons.readValue(
                json.replace(
                    "\"config_version\":2",
                    "\"config_version\":2,\"key_ref\":\"obsolete\"",
                ),
                PostgresSpecificationOss::class.java,
            )
        }
    }

    @Test
    fun `baseline config works without encryption and without KMS`() {
        val spec =
            Jsons.readValue(
                """{"host":"localhost","database":"test","username":"test"}""",
                PostgresSpecificationOss::class.java,
            )
        assertNull(PostgresConfigurationFactory().makeWithoutExceptionHandling(spec).encryption)
    }

    @Test
    fun `missing encryption artifacts cannot reach check SQL or writer setup SQL`() {
        val config =
            PostgresConfigurationFactory()
                .makeWithoutExceptionHandling(
                    Jsons.readValue(json, PostgresSpecificationOss::class.java),
                )
        val client = mockk<PostgresAirbyteClient>()
        assertThrows<ConfigErrorException> { PostgresOssChecker(client, config).check() }
        val store = mockk<io.airbyte.integrations.destination.postgres.config.EncryptionPlanStore>()
        io.mockk.every { store.get() } throws
            ConfigErrorException("Encryption catalog is not initialized")
        val writer =
            PostgresWriter(
                mockk(),
                mockk(),
                mockk(),
                client,
                mockk(),
                config,
                store,
                mockk(),
            )
        assertThrows<ConfigErrorException> { runBlocking { writer.setup() } }
        confirmVerified(client)
    }
}
