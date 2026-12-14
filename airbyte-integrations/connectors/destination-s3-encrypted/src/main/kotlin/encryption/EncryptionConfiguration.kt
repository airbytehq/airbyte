/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted.encryption

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import io.airbyte.cdk.ConfigErrorException
import java.nio.file.Files
import java.nio.file.Path

internal fun requireSafe(ok: Boolean, message: String) {
    if (!ok) throw ConfigErrorException(message)
}

internal val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
internal val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

internal fun strictMapper(): ObjectMapper =
    ObjectMapper()
        .registerKotlinModule()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)

@JsonSchemaInject(json = """{"additionalProperties":false}""")
data class EncryptionSpecification(
    val enabled: Boolean = true,
    @get:JsonProperty("config_version") val configVersion: Int = 1,
    @get:JsonProperty("dataset_id") val datasetId: String = "",
    @get:JsonProperty("profile_id") val profileId: String = "",
) {
    @JsonAnySetter
    fun unknown(
        @Suppress("UNUSED_PARAMETER") name: String,
        @Suppress("UNUSED_PARAMETER") value: Any?,
    ) {
        throw ConfigErrorException("Unknown S3 encryption option")
    }

    fun validate() {
        requireSafe(
            enabled && configVersion == 1,
            "S3 encryption must be enabled with config version 1",
        )
        requireSafe(
            ID.matches(datasetId) && ID.matches(profileId),
            "Invalid S3 encryption identity",
        )
    }
}

data class StreamingProfile(
    val provider: String = "",
    @get:JsonProperty("kms_key_uri") val kmsKeyUri: String = "",
    @get:JsonProperty("streaming_algorithm") val algorithm: String = "",
    @get:JsonProperty("file_format_version") val formatVersion: Int = 0,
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

data class StreamingProfiles(
    val version: Int = 0,
    val profiles: Map<String, StreamingProfile> = emptyMap(),
) {
    fun validate() {
        requireSafe(version == 1 && profiles.isNotEmpty(), "Invalid S3 profile registry")
        profiles.forEach { (id, p) ->
            requireSafe(
                ID.matches(id) &&
                    KmsProviders.isSupported(p.provider) &&
                    p.algorithm == EncryptedFileCodec.ALGORITHM &&
                    p.formatVersion == 1,
                "Unsupported S3 encryption profile",
            )
            requireSafe(
                KmsProviders.isValidKeyUri(p.provider, p.kmsKeyUri),
                "Invalid KMS key reference",
            )
        }
        requireSafe(
            profiles.values.map { it.provider }.distinct().size == 1,
            "A profile registry must use a single KMS provider",
        )
    }

    /** The registry's only provider. Call after [validate]. */
    fun provider(): String = profiles.values.first().provider

    companion object {
        fun load(path: Path): StreamingProfiles =
            try {
                requireSafe(Files.size(path) <= 1024 * 1024, "S3 profile registry too large")
                strictMapper()
                    .readValue(Files.readAllBytes(path), StreamingProfiles::class.java)
                    .also { it.validate() }
            } catch (_: Exception) {
                throw ConfigErrorException("Cannot load S3 encryption profiles")
            }
    }
}

class FileEncryptionException(val code: String = "CRYPTO_FAILURE") :
    IllegalStateException("S3 file encryption failed ($code)")

internal fun cryptoFailure(error: Throwable): FileEncryptionException {
    var cause: Throwable? = error
    repeat(8) {
        if (cause is com.google.api.gax.rpc.ApiException)
            return FileEncryptionException(
                (cause as com.google.api.gax.rpc.ApiException).statusCode.code.name
            )
        if (cause is OpenBaoException) return FileEncryptionException((cause as OpenBaoException).code)
        cause = cause?.cause
    }
    return FileEncryptionException()
}
