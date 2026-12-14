/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil
import kotlin.system.exitProcess

/** Fixed 10x2 synthetic crypto benchmark. Not a database or Airbyte sync benchmark. */
object GcpKmsSmallBenchmark {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            require(args.size == 3)
            val registry = EncryptionArtifactsLoader().profiles(Path.of(args[0]))
            val profileId = args[1]
            require(registry.profiles.containsKey(profileId))
            val output = Path.of(args[2])
            // Reserve a private new output before any KMS requests; never overwrite artifacts.
            Files.createFile(
                output,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
            )
            try {
                val timings = mutableListOf<Double>()
                val start = System.nanoTime()
                val rows =
                    EnvelopeProvider.open(registry).use { provider ->
                        val writer = provider.encryptor(profileId)
                        (1..10).map { index ->
                            val rawId = UUID.randomUUID().toString()
                            val row = linkedMapOf("_airbyte_raw_id" to rawId)
                            for (field in listOf("email", "phone")) {
                                val value =
                                    if (field == "email") "user-$index@example.test"
                                    else "synthetic-phone-$index"
                                val context =
                                    EncryptionContext(
                                        "kms-benchmark-v1",
                                        "users-v1",
                                        "$field-v1",
                                        rawId,
                                    )
                                val before = System.nanoTime()
                                val ciphertext = writer.encrypt(value, LogicalType.STRING, context)
                                timings.add((System.nanoTime() - before) / 1_000_000.0)
                                row[field] = Base64.getEncoder().encodeToString(ciphertext)
                            }
                            row[TinkFieldEncryptor.KEYSET_COLUMN] =
                                "\\x" + java.util.HexFormat.of().formatHex(writer.encryptedKeyset)
                            row
                        }
                    }
                val totalMs = (System.nanoTime() - start) / 1_000_000.0
                val sorted = timings.sorted()
                val metrics =
                    mapOf(
                        "rows" to 10,
                        "encrypted_columns" to 2,
                        "logical_encrypt_calls" to 20,
                        "kms_rpc_attempt_ceiling" to 3,
                        "actual_rpc_attempts" to null,
                        "concurrency" to 1,
                        "warmup_calls" to 0,
                        "first_field_ms" to timings.first(),
                        "field_p50_ms" to sorted[ceil(sorted.size * 0.50).toInt() - 1],
                        "field_p95_ms" to sorted[ceil(sorted.size * 0.95).toInt() - 1],
                        "total_ms_including_client_setup_and_close" to totalMs,
                        "rows_per_second_including_client_setup_and_close" to 10_000.0 / totalMs,
                    )
                Files.writeString(
                    output,
                    ObjectMapper()
                        .writerWithDefaultPrettyPrinter()
                        .writeValueAsString(
                            mapOf(
                                "format_version" to 1,
                                "synthetic_small_benchmark" to true,
                                "profile_id" to profileId,
                                "rows" to rows,
                                "writer_metrics" to metrics,
                            ),
                        ),
                )
                println("KMS small benchmark: 10 rows, 20 encrypted fields; no plaintext logged")
            } catch (error: Exception) {
                Files.deleteIfExists(output)
                throw error
            }
        } catch (_: Exception) {
            System.err.println("KMS small benchmark failed; check arguments, ADC, registry and KMS")
            exitProcess(1)
        }
    }
}
