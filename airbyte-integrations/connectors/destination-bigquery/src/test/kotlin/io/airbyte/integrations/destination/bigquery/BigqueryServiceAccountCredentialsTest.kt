/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery

import com.fasterxml.jackson.databind.node.ObjectNode
import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ServiceAccountCredentials
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.load.util.Jsons
import io.airbyte.integrations.destination.bigquery.spec.BatchedStandardInsertConfiguration
import io.airbyte.integrations.destination.bigquery.spec.BigqueryConfiguration
import io.airbyte.integrations.destination.bigquery.spec.BigqueryRegion
import io.airbyte.integrations.destination.bigquery.spec.CdcDeletionMode
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/** Name of the JUnit lock for tests that replace the static methods of [GoogleCredentials]. */
internal const val GOOGLE_CREDENTIALS_STATIC_MOCK = "GoogleCredentials static mock"

// Static mocks are process-wide and test classes run concurrently.
@ResourceLock(GOOGLE_CREDENTIALS_STATIC_MOCK)
class BigqueryServiceAccountCredentialsTest {
    private val requestCount = AtomicInteger()
    private lateinit var server: HttpServer
    private lateinit var serverUrl: String

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            requestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        serverUrl = URI("http", null, "127.0.0.1", server.address.port, null, null, null).toString()

        mockkStatic(GoogleCredentials::class, ServiceAccountCredentials::class)
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(GoogleCredentials::class, ServiceAccountCredentials::class)
        server.stop(0)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "\uFEFF"])
    fun `a service account key is accepted`(prefix: String) {
        val credentials = serviceAccountCredentials(prefix + serviceAccountKey())

        assertEquals("writer@project.iam.gserviceaccount.com", credentials.clientEmail)
    }

    @Test
    fun `the BigQuery client uses the service account key`() {
        val bigquery = BigqueryBeansFactory().getBigqueryClient(config(serviceAccountKey()))

        val credentials = bigquery.options.credentials as ServiceAccountCredentials
        assertEquals("writer@project.iam.gserviceaccount.com", credentials.clientEmail)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidJsonCredentials")
    fun `invalid JSON is rejected with a JSON parse error`(
        @Suppress("UNUSED_PARAMETER") name: String,
        credentialsJson: String,
    ) {
        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(credentialsJson) }

        assertEquals(INVALID_SERVICE_ACCOUNT_KEY_JSON_MESSAGE, e.message)
        assertNull(e.cause)
        assertNoCredentialsBuiltAndNoRequestSent()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidJsonCredentials")
    fun `the BigQuery client is not built for invalid JSON`(
        @Suppress("UNUSED_PARAMETER") name: String,
        credentialsJson: String,
    ) {
        val e =
            assertThrows<ConfigErrorException> {
                BigqueryBeansFactory().getBigqueryClient(config(credentialsJson))
            }

        assertEquals(INVALID_SERVICE_ACCOUNT_KEY_JSON_MESSAGE, e.message)
        assertNull(e.cause)
        assertNoCredentialsBuiltAndNoRequestSent()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedCredentials")
    fun `anything other than a service account key is rejected`(
        @Suppress("UNUSED_PARAMETER") name: String,
        credentialsJson: String,
    ) {
        val json = credentialsJson.replace(SERVER_URL_PLACEHOLDER, serverUrl)

        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(json) }

        assertEquals(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNoCredentialsBuiltAndNoRequestSent()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedCredentials")
    fun `the BigQuery client is not built for anything other than a service account key`(
        @Suppress("UNUSED_PARAMETER") name: String,
        credentialsJson: String,
    ) {
        val json = credentialsJson.replace(SERVER_URL_PLACEHOLDER, serverUrl)

        val e =
            assertThrows<ConfigErrorException> {
                BigqueryBeansFactory().getBigqueryClient(config(json))
            }

        assertEquals(NOT_A_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNoCredentialsBuiltAndNoRequestSent()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unreadableServiceAccountKeys")
    fun `a service account key that cannot be read is rejected`(
        @Suppress("UNUSED_PARAMETER") name: String,
        credentialsJson: String,
    ) {
        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(credentialsJson) }

        assertEquals(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNull(e.cause)
        assertEquals(0, requestCount.get(), "requests received by the local server")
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
    fun `a service account key with a field of the wrong type is rejected`(field: String) {
        val key = Jsons.readTree(serviceAccountKey()) as ObjectNode
        key.put(field, 123)

        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(key.toString()) }

        assertEquals(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNull(e.cause)
        assertEquals(0, requestCount.get(), "requests received by the local server")
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "https://oauth2.googleapis.com/token",
                "https://accounts.google.com/o/oauth2/token",
            ],
    )
    fun `a key with a Google token endpoint requests tokens from the fixed endpoint`(
        tokenUri: String,
    ) {
        val key = Jsons.readTree(serviceAccountKey()) as ObjectNode
        key.put("token_uri", tokenUri)

        val credentials = serviceAccountCredentials(key.toString())

        assertEquals(URI.create(GOOGLE_TOKEN_ENDPOINT), credentials.tokenServerUri)
    }

    @Test
    fun `a key without token_uri requests tokens from the fixed endpoint`() {
        val credentials = serviceAccountCredentials(serviceAccountKey())

        assertEquals(URI.create(GOOGLE_TOKEN_ENDPOINT), credentials.tokenServerUri)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "https://example.com/token",
                "https://oauth2.googleapis.com/other",
                "https://oauth2.googleapis.com/token/",
                "https://oauth2.googleapis.com/token?key=value",
                "https://oauth2.googleapis.com:8443/token",
                "http" + "://oauth2.googleapis.com/token",
                "HTTPS://OAUTH2.GOOGLEAPIS.COM/token",
                "https://oauth2.googleapis.com.example.com/token",
                " https://oauth2.googleapis.com/token",
                "{server}/token",
                "",
            ],
    )
    fun `a key with another token_uri is rejected`(tokenUri: String) {
        val key = Jsons.readTree(serviceAccountKey()) as ObjectNode
        key.put("token_uri", tokenUri.replace(SERVER_URL_PLACEHOLDER, serverUrl))

        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(key.toString()) }

        assertEquals(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNull(e.cause)
        assertEquals(0, requestCount.get(), "requests received by the local server")
    }

    @ParameterizedTest
    @ValueSource(strings = ["googleapis.com", "", " ", "\t"])
    fun `a key with the universe domain googleapis_com or a blank one uses googleapis_com`(
        universeDomain: String,
    ) {
        val key = Jsons.readTree(serviceAccountKey()) as ObjectNode
        key.put("universe_domain", universeDomain)

        val credentials = serviceAccountCredentials(key.toString())

        assertEquals("googleapis.com", credentials.universeDomain)
    }

    @Test
    fun `a key without universe_domain uses googleapis_com`() {
        val credentials = serviceAccountCredentials(serviceAccountKey())

        assertEquals("googleapis.com", credentials.universeDomain)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "example.com",
                "GOOGLEAPIS.COM",
                "googleapis.com.example.com",
                " googleapis.com",
                "\u00A0",
                "\u2003",
            ],
    )
    fun `a key with another universe_domain is rejected`(universeDomain: String) {
        val key = Jsons.readTree(serviceAccountKey()) as ObjectNode
        key.put("universe_domain", universeDomain)

        val e = assertThrows<ConfigErrorException> { serviceAccountCredentials(key.toString()) }

        assertEquals(INCOMPLETE_SERVICE_ACCOUNT_KEY_MESSAGE, e.message)
        assertNull(e.cause)
    }

    private fun assertNoCredentialsBuiltAndNoRequestSent() {
        verify(exactly = 0) { GoogleCredentials.fromStream(any<InputStream>()) }
        verify(exactly = 0) { ServiceAccountCredentials.fromStream(any<InputStream>()) }
        assertEquals(0, requestCount.get(), "requests received by the local server")
    }

    private fun config(credentialsJson: String) =
        BigqueryConfiguration(
            projectId = "project",
            jobProjectId = "project",
            datasetLocation = BigqueryRegion.US,
            datasetId = "dataset",
            loadingMethod = BatchedStandardInsertConfiguration,
            credentialsJson = credentialsJson,
            cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
            internalTableDataset = "airbyte_internal",
            legacyRawTablesOnly = false,
        )

    private fun serviceAccountKey(): String {
        val privateKey =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair().private
        val pem =
            "-----BEGIN PRIVATE KEY-----\\n" +
                Base64.getEncoder().encodeToString(privateKey.encoded) +
                "\\n-----END PRIVATE KEY-----\\n"
        return """
            {
              "type": "service_account",
              "project_id": "project",
              "private_key_id": "key-id",
              "private_key": "$pem",
              "client_email": "writer@project.iam.gserviceaccount.com",
              "client_id": "1234567890"
            }
        """
            .trimIndent()
    }

    companion object {
        private const val SERVER_URL_PLACEHOLDER = "{server}"

        @JvmStatic
        fun unreadableServiceAccountKeys(): Stream<Arguments> =
            Stream.of(
                Arguments.of("only the type field", """{"type": "service_account"}"""),
                Arguments.of(
                    "private key that is not a key",
                    """
                    {
                      "type": "service_account",
                      "project_id": "project",
                      "private_key_id": "key-id",
                      "private_key": "not a key",
                      "client_email": "writer@project.iam.gserviceaccount.com",
                      "client_id": "1234567890"
                    }
                    """
                        .trimIndent(),
                ),
            )

        @JvmStatic
        fun invalidJsonCredentials(): Stream<Arguments> =
            Stream.of(
                Arguments.of("invalid JSON", """{"type": "service_account""""),
                Arguments.of("empty string", ""),
                Arguments.of(
                    "text after the JSON object",
                    """{"type": "service_account"} {"type": "service_account"}""",
                ),
                Arguments.of("trailing comma", """{"type": "service_account",}"""),
                Arguments.of(
                    "unescaped newline in string",
                    "{\"type\": \"service_account\", \"private_key\": \"line1\nline2\"}",
                ),
            )

        @JvmStatic
        fun rejectedCredentials(): Stream<Arguments> =
            Stream.of(
                Arguments.of(
                    "external_account",
                    """
                    {
                      "type": "external_account",
                      "audience": "//iam.googleapis.com/projects/1/locations/global/workloadIdentityPools/pool/providers/provider",
                      "subject_token_type": "urn:ietf:params:oauth:token-type:jwt",
                      "token_url": "$SERVER_URL_PLACEHOLDER/token",
                      "service_account_impersonation_url": "$SERVER_URL_PLACEHOLDER/impersonate",
                      "credential_source": {"url": "$SERVER_URL_PLACEHOLDER/subject-token"}
                    }
                    """
                        .trimIndent(),
                ),
                Arguments.of(
                    "impersonated_service_account",
                    """
                    {
                      "type": "impersonated_service_account",
                      "service_account_impersonation_url": "$SERVER_URL_PLACEHOLDER/impersonate",
                      "source_credentials": {
                        "type": "authorized_user",
                        "client_id": "client-id",
                        "client_secret": "client-secret",
                        "refresh_token": "refresh-token"
                      }
                    }
                    """
                        .trimIndent(),
                ),
                Arguments.of(
                    "authorized_user",
                    """
                    {
                      "type": "authorized_user",
                      "client_id": "client-id",
                      "client_secret": "client-secret",
                      "refresh_token": "refresh-token",
                      "token_uri": "$SERVER_URL_PLACEHOLDER/token"
                    }
                    """
                        .trimIndent(),
                ),
                Arguments.of(
                    "missing type",
                    """{"client_email": "writer@project.iam.gserviceaccount.com"}""",
                ),
                Arguments.of("type is not a string", """{"type": ["service_account"]}"""),
                Arguments.of("JSON that is not an object", """["service_account"]"""),
            )
    }
}
