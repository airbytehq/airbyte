/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64

/** What the classes of this package share: the key store type, encodings and the input digest. */
internal object MaterialSupport {
    const val PKCS12 = "PKCS12"
    private const val PEM_LINE_LENGTH = 64
    private const val INT_BYTES = 4
    private const val BYTE_BITS = 8

    /** An empty in-memory PKCS12 key store. */
    fun newKeyStore(): KeyStore = KeyStore.getInstance(PKCS12).apply { load(null, null) }

    /** The bytes of [keyStore] as a file, protected by [password]. */
    fun serialize(keyStore: KeyStore, password: CharArray): ByteArray =
        ByteArrayOutputStream().also { keyStore.store(it, password) }.toByteArray()

    /** [certificates] as PEM text: one block per certificate, 64 characters per line. */
    fun toPem(certificates: List<X509Certificate>): ByteArray {
        val encoder = Base64.getMimeEncoder(PEM_LINE_LENGTH, byteArrayOf('\n'.code.toByte()))
        val text = buildString {
            for (certificate in certificates) {
                append("-----BEGIN CERTIFICATE-----\n")
                append(encoder.encodeToString(certificate.encoded)).append('\n')
                append("-----END CERTIFICATE-----\n")
            }
        }
        return text.toByteArray(StandardCharsets.US_ASCII)
    }

    /**
     * The key under which a [PrivateMaterialFiles] remembers a file: SHA-256 over [kind], [alias],
     * [suffix] and [material], each with its length so that two inputs cannot run together.
     */
    fun digest(kind: String, alias: String, suffix: String, material: List<ByteArray>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(bytes: ByteArray) {
            val size = bytes.size
            digest.update(ByteArray(INT_BYTES) { (size ushr (BYTE_BITS * it)).toByte() })
            digest.update(bytes)
        }
        listOf(kind, alias, suffix).forEach { add(it.toByteArray(StandardCharsets.UTF_8)) }
        material.forEach(::add)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
