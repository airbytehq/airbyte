/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.postgres.config

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.google.auth.ServiceAccountSigner
import com.google.auth.oauth2.ExternalAccountCredentials
import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ServiceAccountCredentials
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.util.Jsons
import java.io.IOException
import java.util.Collections
import java.util.Properties
import java.util.UUID
import java.util.WeakHashMap
import org.postgresql.PGProperty
import org.postgresql.plugin.AuthenticationPlugin
import org.postgresql.plugin.AuthenticationRequestType

internal const val CLOUD_SQL_LOGIN_SCOPE = "https://www.googleapis.com/auth/sqlservice.login"

internal class CloudSqlIamAuthentication(
    credentials: GoogleCredentials,
    configuredUsername: String?,
) {
    private val credentials = credentials.createScoped(listOf(CLOUD_SQL_LOGIN_SCOPE))

    val username: String =
        try {
                when (credentials) {
                    is ServiceAccountSigner -> credentials.account
                    is ExternalAccountCredentials -> credentials.serviceAccountEmail
                    else -> null
                }
            } catch (_: RuntimeException) {
                throw ConfigErrorException(
                    "Airbyte could not identify the Google service account. Check the workload's Application Default Credentials.",
                )
            }
            ?.takeIf { '@' in it }
            ?.removeSuffix(".gserviceaccount.com")
            ?: configuredUsername?.trim()?.takeIf(String::isNotEmpty)
            ?: throw ConfigErrorException(
                "Enter the Cloud SQL IAM database username when Airbyte cannot determine it from Application Default Credentials.",
            )

    fun password(): CharArray {
        val token =
            try {
                credentials.refreshIfExpired()
                credentials.accessToken?.tokenValue
            } catch (_: IOException) {
                throw TransientErrorException(TOKEN_ERROR)
            } catch (_: RuntimeException) {
                throw TransientErrorException(TOKEN_ERROR)
            }
        return token?.toCharArray() ?: throw TransientErrorException(TOKEN_ERROR)
    }

    companion object {
        private const val TOKEN_ERROR =
            "Airbyte could not obtain a Cloud SQL IAM login token. Check the Google credentials and access to the Google token service."
    }
}

internal fun cloudSqlServiceAccountCredentials(keyJson: String): ServiceAccountCredentials {
    val invalidKey =
        "Enter a valid Google Cloud service account key JSON downloaded from Google Cloud IAM."
    try {
        // A key file must contain exactly one JSON value, not a valid key followed by other data.
        val key: JsonNode =
            Jsons.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(keyJson)
        fun field(name: String): String =
            key.path(name).takeIf(JsonNode::isTextual)?.asText()?.takeIf(String::isNotBlank)
                ?: throw ConfigErrorException(invalidKey)
        if (
            field("type") != "service_account" ||
                !field("client_email").endsWith(".gserviceaccount.com")
        ) {
            throw ConfigErrorException(invalidKey)
        }
        return ServiceAccountCredentials.fromPkcs8(
            field("client_id"),
            field("client_email"),
            field("private_key"),
            field("private_key_id"),
            listOf(CLOUD_SQL_LOGIN_SCOPE),
        )
    } catch (_: IOException) {
        throw ConfigErrorException(invalidKey)
    } catch (_: IllegalArgumentException) {
        throw ConfigErrorException(invalidKey)
    }
}

class CloudSqlIamAuthenticationPlugin(properties: Properties) : AuthenticationPlugin {
    private val providerId: String? = properties.getProperty(PROVIDER_ID)

    override fun getPassword(type: AuthenticationRequestType): CharArray =
        providers[providerId]?.password()
            ?: throw SystemErrorException(
                "Cloud SQL IAM credentials are not available for this connection.",
            )

    companion object {
        internal const val PROVIDER_ID = "airbyteCloudSqlIamProvider"
        internal val pluginProperty = PGProperty.AUTHENTICATION_PLUGIN_CLASS_NAME.getName()

        // Debezium copies string properties. The connector configuration owns the ID; once it is
        // collected, this registry can release the credentials.
        private val providers =
            Collections.synchronizedMap(WeakHashMap<String, CloudSqlIamAuthentication>())

        internal fun register(authentication: CloudSqlIamAuthentication): Map<String, String> {
            val id = UUID.randomUUID().toString()
            providers[id] = authentication
            return mapOf(
                pluginProperty to CloudSqlIamAuthenticationPlugin::class.java.name,
                PROVIDER_ID to id,
            )
        }
    }
}
