/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

/** Configuration guard; table/mode and secure-parse gates are independently enforced on writes. */
object EncryptionWriteGuard {
    fun requireAvailable(config: EncryptionSpecification?) {
        config?.validate()
    }

    /** Check uses synthetic data, independent of the randomized checker stream/catalog. */
    fun checkPreflight(config: EncryptionSpecification?) {
        if (config?.enabled != true) return
        config.validate()
        val loader = EncryptionArtifactsLoader()
        fun mounted(name: String): java.nio.file.Path {
            val path = System.getenv(name)
            requireConfig(!path.isNullOrBlank(), "Missing mounted encryption artifact: $name")
            return java.nio.file.Path.of(path!!)
        }
        val profiles = loader.profiles(mounted("AIRBYTE_ENCRYPTION_PROFILES_PATH"))
        requireConfig(config.profileId in profiles.profiles, "Unknown encryption profile")
        EnvelopeProvider.open(profiles).use { provider ->
            val first = config.policies.first()
            provider
                .encryptor(config.profileId)
                .encrypt(
                    "secure-postgres-check",
                    LogicalType.STRING,
                    EncryptionContext(
                        config.datasetId,
                        first.streamId,
                        "preflight-v1",
                        java.util.UUID.randomUUID().toString(),
                    ),
                )
        }
    }
}
