/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.google.api.gax.rpc.ApiException
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.protobuf.ByteString
import java.security.GeneralSecurityException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

class FieldEncryptionException(val code: String = "CRYPTO_FAILURE") :
    IllegalStateException("Field encryption failed ($code)")

/** One fresh keyset per writer/profile; only its encrypted serialization leaves this process. */
class TinkFieldEncryptor(
    private val profileId: String,
    registry: ProfileRegistry,
    private val remoteKek: Aead,
) {
    private val envelopeCodec = StoredEncryptedFieldCodec(registry)
    private val payloadCodec = TypedFieldCodec()
    private val compression = GzipPayloadCodec()

    private data class Session(val aead: Aead, val encrypted: ByteArray, val digest: ByteString)

    private val session: Session by
        lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            try {
                val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                val encrypted =
                    TinkProtoKeysetFormat.serializeEncryptedKeyset(
                        handle,
                        remoteKek,
                        keysetAssociatedData(profileId),
                        RegistryConfiguration.get(),
                    )
                Session(
                    handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java),
                    encrypted,
                    ByteString.copyFrom(MessageDigest.getInstance("SHA-256").digest(encrypted)),
                )
            } catch (error: GeneralSecurityException) {
                throw sanitizedCryptoError(error)
            } catch (error: RuntimeException) {
                throw sanitizedCryptoError(error)
            }
        }

    /** Defensive copy: callers cannot mutate the keyset paired with this primitive. */
    val encryptedKeyset: ByteArray
        get() = session.encrypted.copyOf()

    companion object {
        const val KEYSET_COLUMN = "_airbyte_encrypted_keyset"
        const val MAX_KEYSET_BYTES = 64 * 1024

        fun keysetAssociatedData(profileId: String): ByteArray =
            ("io.airbyte.destination-secure-postgres/keyset/v1:" + profileId).toByteArray(
                Charsets.UTF_8,
            )
    }

    init {
        requireConfig(
            registry.profiles.containsKey(profileId),
            "Encryption profile is not allowlisted",
        )
        AeadConfig.register()
    }

    fun encrypt(value: Any?, type: LogicalType, context: EncryptionContext): ByteArray {
        val header = EncryptionEnvelopeHeader(profileId, context.streamId, context.fieldId)
        envelopeCodec.associatedData(header, context) // Reject invalid context before any KMS call.
        val payload = compression.compress(payloadCodec.encode(value, type))
        try {
            val current = session
            val boundHeader = header.copy(keysetSha256 = current.digest)
            val aad = envelopeCodec.associatedData(boundHeader, context)
            return envelopeCodec.encode(boundHeader, current.aead.encrypt(payload, aad), context)
        } catch (error: GeneralSecurityException) {
            throw sanitizedCryptoError(error)
        } catch (error: RuntimeException) {
            throw sanitizedCryptoError(error)
        }
    }

    suspend fun encryptAsync(
        value: Any?,
        type: LogicalType,
        context: EncryptionContext,
    ): ByteArray = runInterruptible(Dispatchers.IO) { encrypt(value, type, context) }
}

internal fun sanitizedCryptoError(error: Throwable): FieldEncryptionException {
    if (error is FieldEncryptionException) return error
    var current: Throwable? = error
    repeat(8) {
        if (current is ApiException) {
            val code = current.statusCode.code.name
            return FieldEncryptionException(code)
        }
        if (current is OpenBaoException) {
            return FieldEncryptionException(current.code)
        }
        current = current?.cause
    }
    return FieldEncryptionException()
}
