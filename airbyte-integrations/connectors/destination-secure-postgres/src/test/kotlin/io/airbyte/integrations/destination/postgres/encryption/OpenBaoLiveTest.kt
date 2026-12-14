/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * Opt-in: writes one Kotlin-encrypted field through a real OpenBao Proxy so the Python reader can
 * open it (`tools/decryption/openbao/verify_kotlin_output.py`). Skipped unless
 * `OPENBAO_LIVE_ADDR` is set, e.g. `http://127.0.0.1:18100` from `kubectl port-forward`.
 * Optional: `OPENBAO_LIVE_KEY_URI` (default `openbao://transit_test/keys/test-key`) and
 * `OPENBAO_LIVE_OUT` (default `build/openbao-live`). No credential is read: the Proxy
 * authenticates. Use a Proxy that points at a test key.
 */
@EnabledIfEnvironmentVariable(named = "OPENBAO_LIVE_ADDR", matches = ".+")
class OpenBaoLiveTest {
    private val profile = "pii-bao-live-v1"
    private val dataset = "bao-live-v1"

    @Test
    fun `kotlin writer output goes through the proxy and is saved for the python reader`() {
        val env =
            mapOf(
                OpenBaoAddress.ADDRESS_ENV to System.getenv("OPENBAO_LIVE_ADDR"),
                OpenBaoAddress.ALLOW_INSECURE_ENV to "true",
            )
        val registry =
            ProfileRegistry(
                profiles =
                    mapOf(
                        profile to
                            EncryptionProfile(
                                provider = KmsProviders.OPENBAO_TRANSIT,
                                kmsKeyUri =
                                    System.getenv("OPENBAO_LIVE_KEY_URI")
                                        ?: "openbao://transit_test/keys/test-key",
                            ),
                    ),
            )
        val rawId = UUID.randomUUID().toString()
        val value = "alice-${UUID.randomUUID()}@example.com"
        EnvelopeProvider.open(registry) { env[it] }.use { provider ->
            val encryptor = provider.encryptor(profile)
            val context = EncryptionContext(dataset, "users-v1", "email-v1", rawId)
            val envelope = encryptor.encrypt(value, LogicalType.STRING, context)
            val keyset = encryptor.encryptedKeyset
            assertTrue(String(keyset, Charsets.ISO_8859_1).contains("vault:v"))

            val hex = HexFormat.of()
            val out = Path.of(System.getenv("OPENBAO_LIVE_OUT") ?: "build/openbao-live")
            Files.createDirectories(out)
            ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                    out.resolve("kotlin-openbao-field.json").toFile(),
                    mapOf(
                        "profile_id" to profile,
                        "dataset_id" to dataset,
                        "stream_id" to "users-v1",
                        "field_id" to "email-v1",
                        "raw_id" to rawId,
                        "expected" to value,
                        "envelope_hex" to hex.formatHex(envelope),
                        "keyset_hex" to hex.formatHex(keyset),
                    ),
                )
        }
    }
}
