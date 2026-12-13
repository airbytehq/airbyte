/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.postgres

import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ImpersonatedCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.postgres.config.CLOUD_SQL_LOGIN_SCOPE
import io.airbyte.integrations.source.postgres.config.CloudSqlIamAuthentication
import io.airbyte.integrations.source.postgres.config.CloudSqlIamAuthenticationPlugin
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationFactory
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationSpecification
import io.mockk.every
import io.mockk.mockk
import java.security.KeyPairGenerator
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PostgresSourceCloudSqlIamConfigurationTest {
    @Test
    fun hostedCloudRequiresServiceAccountKey() {
        val spec =
            PostgresSourceCloudHostCheckTest.config("db.example.com").apply {
                cloudSqlIamAuth = true
                cloudSqlServiceAccountKeyJson = " "
            }
        val cloud = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT
        val output = CliRunner.source("check", spec, null, null, cloud).run()
        assertTrue(
            output
                .statuses()
                .single()
                .message
                .contains("Enter a Google Cloud Service Account Key JSON"),
        )
    }

    @Test
    fun rejectsEntraAndCloudSqlIamTogether() {
        val spec =
            PostgresSourceConfigurationSpecification().apply {
                cloudSqlIamAuth = true
                servicePrincipalAuth = true
            }
        val exception =
            assertThrows<ConfigErrorException> {
                PostgresSourceConfigurationFactory().makeWithoutExceptionHandling(spec)
            }
        assertEquals(
            "Choose either Google Cloud SQL IAM authentication or Azure Entra service principal authentication, not both.",
            exception.message,
        )
    }

    @Test
    fun parsesSecretKeyAndDerivesServiceAccountUsername() {
        val privateKey =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        val key =
            Jsons.objectNode()
                .put("type", "service_account")
                .put("client_id", "test-client")
                .put("client_email", "reader@example-project.iam.gserviceaccount.com")
                .put("private_key_id", "test-key")
                .put(
                    "private_key",
                    "-----BEGIN PRIVATE KEY-----\n${Base64.getEncoder().encodeToString(privateKey.encoded)}\n-----END PRIVATE KEY-----",
                )
        val json =
            Jsons.valueToTree<ObjectNode>(
                    PostgresSourceCloudHostCheckTest.config("db.example.com"),
                )
                .put("cloud_sql_iam_auth", true)
                .put("cloud_sql_service_account_key_json", key.toString())
        json.remove("username")
        val spec = Jsons.treeToValue(json, PostgresSourceConfigurationSpecification::class.java)
        val config =
            PostgresSourceConfigurationFactory(
                    featureFlags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
                .make(spec)
        assertEquals("reader@example-project.iam", config.jdbcProperties["user"])
        assertNull(config.jdbcProperties["password"])
        assertEquals(
            CloudSqlIamAuthenticationPlugin::class.java.name,
            config.jdbcProperties[CloudSqlIamAuthenticationPlugin.pluginProperty],
        )
        assertFalse(config.toString().contains("BEGIN PRIVATE KEY"))
        val schema = CliRunner.source("spec").run().specs().single().connectionSpecification
        assertTrue(
            schema
                .path("properties")
                .path("cloud_sql_service_account_key_json")
                .path("airbyte_secret")
                .asBoolean(),
        )
        assertFalse(schema.path("required").any { it.asText() == "username" })
    }

    @Test
    fun rejectsInvalidKeyWithoutExposingItsContents() {
        val spec =
            PostgresSourceConfigurationSpecification().apply {
                cloudSqlIamAuth = true
                cloudSqlServiceAccountKeyJson =
                    """{"type":"external_account","private_key":"test-secret"}"""
            }
        val exception =
            assertThrows<ConfigErrorException> { PostgresSourceConfigurationFactory().make(spec) }
        assertFalse(exception.message.orEmpty().contains("test-secret"))
        assertNull(exception.cause)
    }

    @Test
    fun usesAdcIdentityWhenAvailableAndRequiresUsernameOtherwise() {
        val impersonated =
            mockk<ImpersonatedCredentials> {
                every { account } returns "reader@example-project.iam.gserviceaccount.com"
                every { createScoped(listOf(CLOUD_SQL_LOGIN_SCOPE)) } returns this
            }
        assertEquals(
            "reader@example-project.iam",
            CloudSqlIamAuthentication(impersonated, "other").username,
        )
        val unknown =
            mockk<GoogleCredentials> {
                every { createScoped(listOf(CLOUD_SQL_LOGIN_SCOPE)) } returns this
            }
        assertEquals(
            "user@example.com",
            CloudSqlIamAuthentication(unknown, "user@example.com").username,
        )
        assertThrows<ConfigErrorException> { CloudSqlIamAuthentication(unknown, " ") }
    }
}
