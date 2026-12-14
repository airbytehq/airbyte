/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import com.fasterxml.jackson.databind.ObjectMapper
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir

/**
 * Opt-in: writes one Kotlin-encrypted file through a real OpenBao Proxy so the Python reader can
 * open it (reader configuration: `tools/decryption/README.md`). Skipped unless
 * `OPENBAO_LIVE_ADDR` is set, e.g. `http://127.0.0.1:18100` from `kubectl port-forward`.
 * Optional: `OPENBAO_LIVE_KEY_URI` and `OPENBAO_LIVE_OUT` (default `build/openbao-live`).
 */
@EnabledIfEnvironmentVariable(named = "OPENBAO_LIVE_ADDR", matches = ".+")
class OpenBaoLiveTest {
    @TempDir lateinit var dir: Path
    private val profile = "s3-bao-live-v1"
    private val dataset = "bao-live-v1"

    @Test
    fun `kotlin file output goes through the proxy and is saved for the python reader`() {
        val env =
            mapOf(
                OpenBaoAddress.ADDRESS_ENV to System.getenv("OPENBAO_LIVE_ADDR"),
                OpenBaoAddress.ALLOW_INSECURE_ENV to "true",
            )
        val registry =
            StreamingProfiles(
                version = 1,
                profiles =
                    mapOf(
                        profile to
                            StreamingProfile(
                                KmsProviders.OPENBAO_TRANSIT,
                                System.getenv("OPENBAO_LIVE_KEY_URI")
                                    ?: "openbao://transit_test/keys/test-key",
                                EncryptedFileCodec.ALGORITHM,
                                1,
                            ),
                    ),
            )
        val clear = ByteArray(3 * 1024 * 1024 + 17) { (it % 251).toByte() }
        val fileId = UUID.randomUUID().toString()
        StreamingProvider.open(registry) { env[it] }.use { provider ->
            val encrypted =
                provider
                    .encryptor(profile)
                    .encrypt(clear.inputStream(), clear.size.toLong(), dataset, fileId, dir)
            val out = Path.of(System.getenv("OPENBAO_LIVE_OUT") ?: "build/openbao-live")
            Files.createDirectories(out)
            val saved = out.resolve("kotlin-openbao-file.tink")
            Files.copy(encrypted, saved, StandardCopyOption.REPLACE_EXISTING)
            ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                    out.resolve("kotlin-openbao-file.json").toFile(),
                    mapOf(
                        "profile_id" to profile,
                        "dataset_id" to dataset,
                        "file_id" to fileId,
                        "file" to saved.toAbsolutePath().toString(),
                        "plaintext_sha256" to
                            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(clear)),
                        "plaintext_size" to clear.size,
                    ),
                )
        }
    }
}
