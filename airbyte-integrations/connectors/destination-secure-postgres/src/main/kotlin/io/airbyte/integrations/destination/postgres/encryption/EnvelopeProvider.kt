/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.google.api.gax.rpc.StatusCode
import com.google.cloud.kms.v1.KeyManagementServiceClient
import com.google.cloud.kms.v1.KeyManagementServiceSettings
import com.google.crypto.tink.Aead
import com.google.crypto.tink.integration.gcpkms.GcpKmsAead
import java.io.IOException
import java.security.GeneralSecurityException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Key-encryption-key backend that wraps the per-process keyset. One implementation per provider. */
interface RemoteKek : AutoCloseable {
    fun aead(profile: EncryptionProfile): Aead
}

/** Google Cloud KMS. Uses ADC/WIF; only opened explicitly by a caller. */
class GcpKmsKek private constructor(private val client: KeyManagementServiceClient) : RemoteKek {
    override fun aead(profile: EncryptionProfile): Aead =
        GcpKmsAead.builder()
            .setKeyName(profile.kmsKeyUri.removePrefix("gcp-kms://"))
            .setKeyManagementServiceClient(client)
            .build()

    override fun close() {
        client.shutdownNow()
        try {
            client.awaitTermination(5, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        fun open(): GcpKmsKek {
            try {
                return GcpKmsKek(KeyManagementServiceClient.create(settings()))
            } catch (_: IOException) {
                throw FieldEncryptionException("CREDENTIALS_OR_TRANSPORT")
            } catch (error: RuntimeException) {
                throw sanitizedCryptoError(error)
            }
        }

        internal fun settings(): KeyManagementServiceSettings {
            val builder = KeyManagementServiceSettings.newBuilder()
            // Only transient statuses retry. Auth/config/permission failures fail immediately.
            val retry =
                builder
                    .encryptSettings()
                    .retrySettings
                    .toBuilder()
                    .setInitialRetryDelayDuration(Duration.ofMillis(200))
                    .setRetryDelayMultiplier(2.0)
                    .setMaxRetryDelayDuration(Duration.ofSeconds(1))
                    .setInitialRpcTimeoutDuration(Duration.ofSeconds(3))
                    .setRpcTimeoutMultiplier(1.0)
                    .setMaxRpcTimeoutDuration(Duration.ofSeconds(3))
                    .setTotalTimeoutDuration(Duration.ofSeconds(10))
                    .setMaxAttempts(3)
                    .build()
            builder
                .encryptSettings()
                .setRetryableCodes(
                    StatusCode.Code.UNAVAILABLE,
                    StatusCode.Code.RESOURCE_EXHAUSTED,
                    StatusCode.Code.DEADLINE_EXCEEDED,
                )
                .setRetrySettings(retry)
            // A writer never calls decrypt; bound it too for explicit IAM probe tooling.
            builder
                .decryptSettings()
                .setRetryableCodes(
                    StatusCode.Code.UNAVAILABLE,
                    StatusCode.Code.RESOURCE_EXHAUSTED,
                    StatusCode.Code.DEADLINE_EXCEEDED,
                )
                .setRetrySettings(retry)
            return builder.build()
        }
    }
}

/** OpenBao Transit through the OpenBao Proxy. Holds no credential: the Proxy authenticates. */
class OpenBaoTransitKek internal constructor(private val client: OpenBaoTransitClient) :
    RemoteKek {
    override fun aead(profile: EncryptionProfile): Aead {
        val (mount, key) =
            KmsProviders.openBaoKey(profile.kmsKeyUri) ?: throw FieldEncryptionException()
        return OpenBaoTransitAead(client, mount, key)
    }

    override fun close() = client.close()

    companion object {
        /** Reads the Proxy address from the deployment environment; only called for OpenBao. */
        fun open(env: (String) -> String? = System::getenv): OpenBaoTransitKek =
            OpenBaoTransitKek(OpenBaoTransitClient(OpenBaoAddress.parse(env)))
    }
}

/**
 * Explicitly opened by a caller; never registered as an eager spec/check bean. Provider-neutral:
 * the registry names one KMS provider and [RemoteKek] supplies the wrapping [Aead] per profile.
 */
class EnvelopeProvider
private constructor(
    registry: ProfileRegistry,
    private val kek: RemoteKek,
) : AutoCloseable {
    private val registry = registry.copy(profiles = registry.profiles.toMap())
    private val writers = ConcurrentHashMap<String, TinkFieldEncryptor>()

    fun encryptor(profileId: String): TinkFieldEncryptor {
        val profile =
            registry.profiles[profileId] ?: throw FieldEncryptionException("UNKNOWN_PROFILE")
        return writers.computeIfAbsent(profileId) {
            try {
                TinkFieldEncryptor(profileId, registry, kek.aead(profile))
            } catch (error: GeneralSecurityException) {
                throw sanitizedCryptoError(error)
            } catch (error: RuntimeException) {
                throw sanitizedCryptoError(error)
            }
        }
    }

    override fun close() = kek.close()

    companion object {
        /**
         * Validates the registry first (no credential discovery or network on bad config), then
         * opens the one provider the registry names.
         */
        fun open(
            registry: ProfileRegistry,
            env: (String) -> String? = System::getenv,
        ): EnvelopeProvider {
            registry.validate()
            val kek =
                when (registry.provider()) {
                    KmsProviders.GCP_KMS -> GcpKmsKek.open()
                    KmsProviders.OPENBAO_TRANSIT -> OpenBaoTransitKek.open(env)
                    else -> throw FieldEncryptionException()
                }
            return EnvelopeProvider(registry, kek)
        }

        /** For tests and tools that supply their own [RemoteKek]. */
        internal fun open(registry: ProfileRegistry, kek: RemoteKek): EnvelopeProvider {
            registry.validate()
            return EnvelopeProvider(registry, kek)
        }
    }
}
