/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted.encryption

import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.nio.file.Path

@Singleton
class StreamingEncryptionRuntime {
    private var provider: StreamingProvider? = null

    @Synchronized
    fun session(config: EncryptionSpecification): StreamingSession {
        config.validate()
        if (provider == null) {
            val path = System.getenv("AIRBYTE_S3_ENCRYPTION_PROFILES_PATH")
            requireSafe(!path.isNullOrBlank(), "Missing AIRBYTE_S3_ENCRYPTION_PROFILES_PATH")
            val profiles = StreamingProfiles.load(Path.of(path!!))
            requireSafe(config.profileId in profiles.profiles, "Unknown S3 encryption profile")
            provider = StreamingProvider.open(profiles)
        }
        return provider!!.encryptor(config.profileId)
    }

    @PreDestroy
    @Synchronized
    fun close() {
        provider?.close()
        provider = null
    }
}
