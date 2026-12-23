/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.security.cert.X509Certificate

/**
 * A private key with the certificate that [TestCertificateAuthority] issued for it.
 *
 * The private key leaves this object only as PEM text, through [keyPem].
 */
class TestIdentity
internal constructor(
    private val key: TestKey,
    val certificate: X509Certificate,
    private val intermediates: List<X509Certificate>,
) {
    /** The algorithm of the private key. */
    val algorithm: KeyAlgorithm
        get() = key.algorithm

    /** [certificate] as PEM text. */
    val certificatePem: String = PemText.certificate(certificate)

    /** The certificate followed by its intermediates, leaf first. The root is not included. */
    val chainPem: String =
        (listOf(certificate) + intermediates).joinToString("") { PemText.certificate(it) }

    /**
     * The private key as PEM text.
     *
     * @param passphrase required for the encrypted forms and refused for the others. It is used as
     *   UTF-8 bytes. Each call encrypts with a new salt, so two calls return different text for the
     *   same key.
     * @throws IllegalArgumentException when [format] cannot hold a key of this [algorithm], or when
     *   [passphrase] does not fit [format].
     */
    fun keyPem(
        format: KeyFormat = KeyFormat.PKCS8,
        passphrase: String? = null,
    ): String {
        require(format.supports(key.algorithm)) {
            "$format cannot hold a key of ${key.algorithm}"
        }
        require(format.encrypted == !passphrase.isNullOrEmpty()) {
            if (format.encrypted) "$format needs a passphrase" else "$format takes no passphrase"
        }
        return when (format) {
            KeyFormat.PKCS8 -> PrivateKeyPem.pkcs8(key)
            KeyFormat.PKCS1,
            KeyFormat.SEC1 -> PrivateKeyPem.traditional(key)
            KeyFormat.PKCS8_ENCRYPTED -> PrivateKeyPem.pkcs8Encrypted(key, passphrase!!)
            KeyFormat.LEGACY_ENCRYPTED -> PrivateKeyPem.traditionalEncrypted(key, passphrase!!)
        }
    }

    override fun toString(): String =
        "TestIdentity(${certificate.subjectX500Principal.name}, ${key.algorithm})"
}
