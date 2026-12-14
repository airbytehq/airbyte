/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import io.airbyte.cdk.ConfigErrorException
import java.nio.file.Files
import java.nio.file.Path

enum class LogicalType(@get:JsonValue val wireName: String) {
    STRING("string"),
    INTEGER("integer"),
    DECIMAL("decimal"),
    BOOLEAN("boolean"),
    DATE("date"),
    TIMESTAMP_TZ("timestamp_tz"),
    TIMESTAMP_LOCAL("timestamp_local"),
    TIME_TZ("time_tz"),
    TIME_LOCAL("time_local"),
    JSON("json"),
    BINARY("binary"),
}

enum class StorageEncoding(@get:JsonValue val wireName: String) {
    BYTEA("bytea"),
    JSONB_NODE("jsonb_node"),
}

data class EncryptionFieldPolicy(
    val path: String = "",
    @get:JsonProperty("field_id") val fieldId: String = "",
    val storage: StorageEncoding = StorageEncoding.BYTEA,
)

data class EncryptionPolicy(
    @get:JsonSchemaInject(json = """{"type":["string","null"]}""") val namespace: String? = null,
    val stream: String = "",
    @get:JsonProperty("stream_id") val streamId: String = "",
    val fields: List<EncryptionFieldPolicy> = emptyList(),
)

/** References only: credentials and KEKs never belong in connector configuration. */
@JsonSchemaInject(json = """{"additionalProperties":false}""")
data class EncryptionSpecification(
    val enabled: Boolean = false,
    @get:JsonProperty("config_version") val configVersion: Int = 2,
    @get:JsonProperty("dataset_id") val datasetId: String = "",
    @get:JsonProperty("profile_id") val profileId: String = "",
    @get:JsonProperty("strict_policy") val strictPolicy: Boolean = true,
    @get:JsonProperty("null_handling") val nullHandling: String = "preserve_sql_null",
    val policies: List<EncryptionPolicy> = emptyList(),
) {
    @JsonAnySetter
    fun rejectUnknownOption(
        @Suppress("UNUSED_PARAMETER") name: String,
        @Suppress("UNUSED_PARAMETER") value: Any?,
    ) {
        throw ConfigErrorException("Unknown encryption configuration option")
    }

    fun validate() {
        requireConfig(configVersion == 2, "Unsupported encryption config version")
        requireConfig(nullHandling == "preserve_sql_null", "Unsupported encryption null handling")
        if (!enabled) {
            requireConfig(
                policies.isEmpty(),
                "Disabled encryption cannot contain encryption policies",
            )
            return
        }
        requireId(datasetId, "dataset_id")
        requireId(profileId, "profile_id")
        requireConfig(strictPolicy, "Only strict_policy=true is supported in config v2")
        requireConfig(policies.isNotEmpty(), "Encryption requires at least one stream policy")
        requireConfig(
            policies.map { StreamIdentity(it.namespace, it.stream) }.distinct().size ==
                policies.size,
            "Duplicate encryption stream policies",
        )
        requireConfig(
            policies.map { it.streamId }.distinct().size == policies.size,
            "Duplicate stream_id",
        )
        policies.forEach { policy ->
            requireConfig(policy.stream.isNotBlank(), "Encryption stream name is required")
            requireId(policy.streamId, "stream_id")
            val pointers = policy.fields.map { JsonFieldPath.parse(it.path) }
            requireConfig(
                policy.fields.map { it.fieldId }.distinct().size == policy.fields.size,
                "Duplicate field_id",
            )
            policy.fields.forEach { field ->
                requireId(field.fieldId, "field_id")
                val pointer = JsonFieldPath.parse(field.path)
                requireConfig(
                    !isOperationalField(pointer.segments.first()),
                    "Cannot encrypt an operational field",
                )
                requireConfig(
                    (pointer.segments.size == 1) == (field.storage == StorageEncoding.BYTEA),
                    "Whole columns require bytea; nested paths require jsonb_node",
                )
            }
            pointers.forEachIndexed { i, left ->
                pointers.drop(i + 1).forEach { right ->
                    requireConfig(
                        !left.overlaps(right),
                        "Duplicate or overlapping encryption paths",
                    )
                }
            }
        }
    }
}

data class EncryptionProfile(
    val provider: String = "gcp-kms",
    @get:JsonProperty("kms_key_uri") val kmsKeyUri: String = "",
    @get:JsonProperty("dek_algorithm") val dekAlgorithm: String = "AES-256-GCM",
    @get:JsonProperty("payload_version") val payloadVersion: Int = 1,
)

/** KMS providers a profile may name. Each one accepts only its own key URI scheme. */
object KmsProviders {
    const val GCP_KMS = "gcp-kms"
    const val OPENBAO_TRANSIT = "openbao-transit"

    private val GCP_URI =
        Regex(
            "gcp-kms://projects/[A-Za-z0-9._-]+/locations/[A-Za-z0-9_-]+/keyRings/[A-Za-z0-9_-]+/cryptoKeys/[A-Za-z0-9_-]+",
        )
    private val OPENBAO_URI = Regex("openbao://([A-Za-z0-9_-]+)/keys/([A-Za-z0-9_-]+)")

    fun isSupported(provider: String): Boolean = provider == GCP_KMS || provider == OPENBAO_TRANSIT

    fun isValidKeyUri(provider: String, uri: String): Boolean =
        when (provider) {
            GCP_KMS -> GCP_URI.matches(uri)
            OPENBAO_TRANSIT -> OPENBAO_URI.matches(uri)
            else -> false
        }

    /** Mount and key name of an `openbao://<mount>/keys/<key>` URI; null if it does not match. */
    fun openBaoKey(uri: String): Pair<String, String>? =
        OPENBAO_URI.matchEntire(uri)?.let { it.groupValues[1] to it.groupValues[2] }
}

data class ProfileRegistry(
    val version: Int = 1,
    val profiles: Map<String, EncryptionProfile> = emptyMap(),
) {
    fun validate() {
        requireConfig(version == 1, "Unsupported profile registry version")
        requireConfig(profiles.isNotEmpty(), "Profile registry is empty")
        profiles.forEach { (id, profile) ->
            requireId(id, "profile_id")
            requireConfig(KmsProviders.isSupported(profile.provider), "Unsupported KMS provider")
            requireConfig(profile.dekAlgorithm == "AES-256-GCM", "Unsupported DEK algorithm")
            requireConfig(profile.payloadVersion == 1, "Unsupported payload version")
            requireConfig(
                KmsProviders.isValidKeyUri(profile.provider, profile.kmsKeyUri),
                "Invalid KMS key URI for the profile provider",
            )
        }
        requireConfig(
            profiles.values.map { it.provider }.distinct().size == 1,
            "A profile registry must use a single KMS provider",
        )
    }

    /** The registry's only provider. Call after [validate]. */
    fun provider(): String = profiles.values.first().provider
}

/** Load separate, mounted immutable JSON artifacts; never deserialize a credential here. */
class EncryptionArtifactsLoader {
    private val mapper =
        ObjectMapper()
            .registerKotlinModule()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)

    fun profiles(path: Path): ProfileRegistry =
        read(path, ProfileRegistry::class.java).also { it.validate() }

    private fun <T> read(path: Path, type: Class<T>): T =
        try {
            requireConfig(Files.size(path) <= 1024 * 1024, "Encryption artifact exceeds size limit")
            mapper.readValue(Files.readAllBytes(path), type)
        } catch (e: ConfigErrorException) {
            throw e
        } catch (_: Exception) {
            // Jackson error messages can contain document contents. Do not attach the original
            // cause.
            throw ConfigErrorException(
                "Cannot read or parse encryption ${type.simpleName} artifact",
            )
        }
}

data class StreamIdentity(val namespace: String?, val name: String)

internal fun requireConfig(condition: Boolean, message: String) {
    if (!condition) throw ConfigErrorException(message)
}

internal fun requireId(value: String, name: String) =
    requireConfig(
        Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}").matches(value),
        "Invalid encryption $name",
    )

internal fun isOperationalField(name: String): Boolean =
    name.startsWith("_airbyte_") || name.startsWith("_ab_cdc_")
