/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.api.gax.rpc.ApiException
import com.google.api.gax.rpc.StatusCode
import com.google.cloud.kms.v1.DecryptRequest
import com.google.cloud.kms.v1.EncryptRequest
import com.google.cloud.kms.v1.KeyManagementServiceClient
import com.google.protobuf.ByteString
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import kotlin.system.exitProcess

/** Standalone fixed synthetic data only; never reads source records or starts an Airbyte sync. */
fun main(args: Array<String>) {
    try {
        require(args.size in 3..4 && args[0] in setOf("write", "probe-writer"))
        val registry = EncryptionArtifactsLoader().profiles(Path.of(args[1]))
        val profileId = args[2]
        val profile =
            registry.profiles[profileId] ?: throw FieldEncryptionException("UNKNOWN_PROFILE")
        if (args[0] == "probe-writer") {
            require(args.size == 3)
            // An explicit IAM test, separate from the encrypt-only writer implementation.
            KeyManagementServiceClient.create(GcpKmsKek.settings()).use { client ->
                val keyName = profile.kmsKeyUri.removePrefix("gcp-kms://")
                val wrapped =
                    client
                        .encrypt(
                            EncryptRequest.newBuilder()
                                .setName(keyName)
                                .setPlaintext(ByteString.copyFrom(ByteArray(32) { it.toByte() }))
                                .build(),
                        )
                        .ciphertext
                try {
                    client.decrypt(
                        DecryptRequest.newBuilder().setName(keyName).setCiphertext(wrapped).build(),
                    )
                    throw FieldEncryptionException("WRITER_HAS_DECRYPT_PERMISSION")
                } catch (error: ApiException) {
                    if (error.statusCode.code != StatusCode.Code.PERMISSION_DENIED)
                        throw sanitizedCryptoError(error)
                }
            }
            println("writer_encrypt=PASS writer_decrypt=PERMISSION_DENIED")
            return
        }
        require(args.size == 4)
        val values =
            listOf(
                Triple("email", LogicalType.STRING, "alice@example.test"),
                Triple("phone", LogicalType.STRING, "0912345678"),
                Triple("age", LogicalType.INTEGER, 35.toBigInteger()),
                Triple("amount", LogicalType.DECIMAL, BigDecimal("1250.50")),
                Triple(
                    "profile",
                    LogicalType.JSON,
                    """{"age":35,"code":"35","active":true,"nested":[{"n":12345678901234567890.1234567890}],"nil":null}""",
                ),
            )
        val rawId = UUID.randomUUID().toString()
        val vectors =
            EnvelopeProvider.open(registry).use { provider ->
                val encryptor = provider.encryptor(profileId)
                values.map { (name, type, value) ->
                    val context = EncryptionContext("gcp-poc-v1", "users-v1", "poc-$name-v1", rawId)
                    mapOf(
                        "name" to name,
                        "type" to type.wireName,
                        "context" to
                            mapOf(
                                "dataset_id" to context.datasetId,
                                "stream_id" to context.streamId,
                                "field_id" to context.fieldId,
                                "raw_id" to context.rawId,
                                "concrete_path" to null,
                            ),
                        "encrypted_keyset_base64" to
                            Base64.getEncoder().encodeToString(encryptor.encryptedKeyset),
                        "envelope_base64" to
                            Base64.getEncoder()
                                .encodeToString(encryptor.encrypt(value, type, context)),
                    )
                }
            }
        val output = Path.of(args[3])
        Files.createFile(
            output,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
        )
        Files.writeString(
            output,
            ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValueAsString(
                    mapOf("format_version" to 1, "synthetic_gcp_poc" to true, "vectors" to vectors),
                ),
        )
        println(
            "GCP PoC wrote ${vectors.size} synthetic encrypted fields; no decrypted values logged",
        )
    } catch (error: Exception) {
        val code = if (error is FieldEncryptionException) error.code else "CONFIG_OR_KMS_FAILURE"
        System.err.println(
            "GCP PoC failed ($code); use: write <profiles.json> <profile_id> <new-output.json> or probe-writer <profiles.json> <profile_id>",
        )
        exitProcess(1)
    }
}
