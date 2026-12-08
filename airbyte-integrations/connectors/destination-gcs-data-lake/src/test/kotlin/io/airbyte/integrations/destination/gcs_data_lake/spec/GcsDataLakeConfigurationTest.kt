/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.gcs_data_lake.spec

import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ServiceAccountCredentials
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.destination.gcs_data_lake.catalog.GcsDataLakeCatalogUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.URI
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

internal class GcsDataLakeConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = ["", "\uFEFF"])
    fun `accepts service account keys with the required scopes`(prefix: String) {
        val config = configuration(prefix + serviceAccountJson())

        val credentials =
            assertInstanceOf(ServiceAccountCredentials::class.java, config.googleCredentials)
        assertEquals("test-project", config.projectId)
        assertEquals("test@test-project.iam.gserviceaccount.com", credentials.clientEmail)
        assertEquals(
            setOf(
                "https://www.googleapis.com/auth/cloud-platform",
                "https://www.googleapis.com/auth/devstorage.read_write",
                "https://www.googleapis.com/auth/bigquery",
            ),
            credentials.scopes.toSet(),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "external_account",
                "impersonated_service_account",
                "authorized_user",
                "missing",
                "null",
                "number",
                "invalid",
                "trailing",
                "empty",
            ],
    )
    fun `rejects JSON without a service account type before credential loading`(input: String) {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(400, -1)
            exchange.close()
        }
        server.start()
        try {
            val endpoint =
                URI("http", null, "127.0.0.1", server.address.port, "/", null, null).toString()
            val fields =
                mutableMapOf<String, Any?>(
                    "type" to input,
                    "audience" to "test-audience",
                    "subject_token_type" to "urn:ietf:params:oauth:token-type:jwt",
                    "credential_source" to mapOf("url" to endpoint),
                    "token_url" to endpoint,
                    "token_uri" to endpoint,
                    "service_account_impersonation_url" to endpoint,
                    "client_id" to "test-client",
                    "client_secret" to "test-secret",
                    "refresh_token" to "test-token",
                    "source_credentials" to
                        mapOf(
                            "type" to "authorized_user",
                            "client_id" to "test-client",
                            "client_secret" to "test-secret",
                            "refresh_token" to "test-token",
                        ),
                )
            when (input) {
                "missing" -> fields.remove("type")
                "null" -> fields["type"] = null
                "number" -> fields["type"] = 1
                "trailing" -> fields["type"] = "service_account"
            }
            val json =
                when (input) {
                    "invalid" -> "{invalid JSON"
                    "empty" -> ""
                    "trailing" -> Jsons.writeValueAsString(fields) + " {}"
                    else -> Jsons.writeValueAsString(fields)
                }
            mockkStatic(GoogleCredentials::class, ServiceAccountCredentials::class) {
                every { GoogleCredentials.fromStream(any<InputStream>()) } throws
                    AssertionError("Unexpected credential loading")
                every { ServiceAccountCredentials.fromStream(any<InputStream>()) } throws
                    AssertionError("Unexpected credential loading")
                val catalogUtil = GcsDataLakeCatalogUtil(mockk())
                val catalogs =
                    listOf(
                        BigLakeCatalogConfiguration("test-catalog", "us"),
                        PolarisCatalogConfiguration(
                            endpoint,
                            "test-catalog",
                            "test-client",
                            "test-secret",
                        ),
                    )
                for (catalog in catalogs) {
                    val exception =
                        assertThrows<ConfigErrorException> {
                            catalogUtil.toCatalogProperties(configuration(json, catalog))
                        }
                    assertEquals(
                        "Invalid service_account_json. Provide a valid JSON service account key with type 'service_account'.",
                        exception.message,
                    )
                    assertNull(exception.cause)
                }
                verify(exactly = 0) { GoogleCredentials.fromStream(any<InputStream>()) }
                verify(exactly = 0) { ServiceAccountCredentials.fromStream(any<InputStream>()) }
            }
            assertEquals(0, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `reports an incomplete service account key as a configuration error`() {
        val exception =
            assertThrows<ConfigErrorException> {
                configuration("""{"type":"service_account"}""").googleCredentials
            }
        assertTrue(exception.message.orEmpty().contains("service_account_json"), exception.message)
        assertNull(exception.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "client_id",
                "client_email",
                "private_key",
                "private_key_id",
                "project_id",
                "token_uri",
                "quota_project_id",
                "universe_domain",
            ],
    )
    fun `reports service account fields with invalid types as configuration errors`(field: String) {
        val json = Jsons.writeValueAsString(mapOf("type" to "service_account", field to 123))

        val exception =
            assertThrows<ConfigErrorException> {
                configuration(json).googleCredentials
            }
        assertEquals(
            "Invalid service_account_json. Provide a valid JSON service account key with type 'service_account'.",
            exception.message,
        )
        assertNull(exception.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "not a private key",
                "-----BEGIN PRIVATE KEY-----\n!!!notbase64!!!\n-----END PRIVATE KEY-----",
                "-----BEGIN PRIVATE KEY-----\nA\n-----END PRIVATE KEY-----",
                "-----BEGIN PRIVATE KEY-----\nAAAAA\n-----END PRIVATE KEY-----",
                "-----BEGIN PRIVATE KEY-----\nAQID\n",
            ],
    )
    fun `reports invalid private key text as configuration errors`(privateKey: String) {
        val json =
            Jsons.writeValueAsString(
                mapOf(
                    "type" to "service_account",
                    "client_id" to "test-client",
                    "client_email" to "test@example.com",
                    "private_key_id" to "test-key",
                    "private_key" to privateKey,
                ),
            )

        val exception =
            assertThrows<ConfigErrorException> {
                configuration(json).googleCredentials
            }
        assertEquals(
            "Invalid service_account_json. Provide a valid JSON service account key with type 'service_account'.",
            exception.message,
        )
        assertNull(exception.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "absent",
                "https://oauth2.googleapis.com/token",
                "https://accounts.google.com/o/oauth2/token",
            ],
    )
    fun `uses the fixed token server for accepted key endpoints`(tokenUri: String) {
        val fields = if (tokenUri == "absent") emptyMap() else mapOf("token_uri" to tokenUri)
        val credentials =
            assertInstanceOf(
                ServiceAccountCredentials::class.java,
                configuration(serviceAccountJson(fields)).googleCredentials,
            )
        assertEquals(URI.create("https://oauth2.googleapis.com/token"), credentials.tokenServerUri)
    }

    @ParameterizedTest
    @ValueSource(strings = ["absent", "googleapis.com", "", " ", "\t", "\u0000\u001f"])
    fun `accepts the default Google universe`(universeDomain: String) {
        val fields =
            if (universeDomain == "absent") emptyMap()
            else mapOf("universe_domain" to universeDomain)
        val credentials =
            assertInstanceOf(
                ServiceAccountCredentials::class.java,
                configuration(serviceAccountJson(fields)).googleCredentials,
            )
        assertEquals("googleapis.com", credentials.universeDomain)
        assertEquals(URI.create("https://oauth2.googleapis.com/token"), credentials.tokenServerUri)
    }

    @ParameterizedTest
    @MethodSource("unsupportedTokenUris")
    fun `rejects unsupported token endpoints before credential loading`(value: Any?) {
        assertInvalidEndpointField("token_uri", value)
    }

    @ParameterizedTest
    @MethodSource("unsupportedUniverseDomains")
    fun `rejects unsupported universe domains before credential loading`(value: Any?) {
        assertInvalidEndpointField("universe_domain", value)
    }

    private fun assertInvalidEndpointField(field: String, value: Any?) {
        val json = """{"type":"service_account","$field":${Jsons.writeValueAsString(value)}}"""
        mockkStatic(GoogleCredentials::class, ServiceAccountCredentials::class) {
            every { GoogleCredentials.fromStream(any<InputStream>()) } throws
                AssertionError("Unexpected credential loading")
            every { ServiceAccountCredentials.fromStream(any<InputStream>()) } throws
                AssertionError("Unexpected credential loading")
            val error = assertThrows<ConfigErrorException> { configuration(json).googleCredentials }
            assertEquals(
                "Invalid service_account_json. Provide a valid JSON service account key with type 'service_account'.",
                error.message,
            )
            assertNull(error.cause)
            verify(exactly = 0) { GoogleCredentials.fromStream(any<InputStream>()) }
            verify(exactly = 0) { ServiceAccountCredentials.fromStream(any<InputStream>()) }
        }
    }

    private fun serviceAccountJson(fields: Map<String, Any?> = emptyMap()): String {
        val privateKey =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        val pem =
            "-----BEGIN PRIVATE KEY-----\n" +
                Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(privateKey.encoded) +
                "\n-----END PRIVATE KEY-----\n"
        return Jsons.writeValueAsString(
            mapOf<String, Any?>(
                "type" to "service_account",
                "project_id" to "test-project",
                "private_key_id" to "test-key",
                "private_key" to pem,
                "client_email" to "test@test-project.iam.gserviceaccount.com",
                "client_id" to "123456789",
            ) + fields,
        )
    }

    companion object {
        @JvmStatic
        fun unsupportedTokenUris(): List<Arguments> =
            listOf(
                    "https://example.com/token",
                    "https://oauth2.googleapis.com/another-path",
                    URI("http", "oauth2.googleapis.com", "/token", null).toString(),
                    "https://oauth2.googleapis.com/token/",
                    "https://oauth2.googleapis.com/token?key=value",
                    "https://oauth2.googleapis.com/token#fragment",
                    "https://oauth2.googleapis.com:443/token",
                    "https://OAUTH2.GOOGLEAPIS.COM/token",
                    " https://oauth2.googleapis.com/token",
                    "",
                    " ",
                    "\t",
                    123,
                    true,
                    null,
                    listOf("https://oauth2.googleapis.com/token"),
                    mapOf("endpoint" to "https://oauth2.googleapis.com/token"),
                )
                .map { Arguments.of(it) }

        @JvmStatic
        fun unsupportedUniverseDomains(): List<Arguments> =
            listOf(
                    "example.com",
                    "GOOGLEAPIS.COM",
                    "googleapis.com.",
                    " googleapis.com",
                    "\u00a0",
                    " \u00a0\t",
                    "\u2003",
                    123,
                    true,
                    null,
                    listOf("googleapis.com"),
                    mapOf("domain" to "googleapis.com"),
                )
                .map { Arguments.of(it) }
    }

    private fun configuration(
        json: String,
        catalog: GcsCatalogConfig = BigLakeCatalogConfiguration("test-catalog", "us"),
    ) =
        GcsDataLakeConfiguration(
            gcsBucketName = "test-bucket",
            serviceAccountJson = json,
            gcpProjectId = null,
            gcpLocation = "us",
            gcsEndpoint = null,
            namespace = "test-namespace",
            gcsCatalogConfiguration =
                GcsCatalogConfiguration("gs://test-bucket/warehouse", "main", catalog),
        )
}
