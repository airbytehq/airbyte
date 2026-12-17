/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

/** The key algorithms of the test certificate authority. */
enum class KeyAlgorithm {
    RSA_2048,
    EC_P256,
    ED25519,
}

/** The PEM forms in which [TestIdentity.keyPem] writes a private key. */
enum class KeyFormat(
    /** True when the form is protected by a passphrase. */
    val encrypted: Boolean,
    private val algorithms: Set<KeyAlgorithm>,
) {
    /** `BEGIN PRIVATE KEY`. */
    PKCS8(false, KeyAlgorithm.entries.toSet()),

    /** `BEGIN RSA PRIVATE KEY`. RSA keys only. */
    PKCS1(false, setOf(KeyAlgorithm.RSA_2048)),

    /** `BEGIN EC PRIVATE KEY`, with the curve name and the public key. EC keys only. */
    SEC1(false, setOf(KeyAlgorithm.EC_P256)),

    /** `BEGIN ENCRYPTED PRIVATE KEY`: PBES2 with PBKDF2 (HMAC-SHA256) and AES-256-CBC. */
    PKCS8_ENCRYPTED(true, KeyAlgorithm.entries.toSet()),

    /**
     * [PKCS1] or [SEC1] with the `Proc-Type: 4,ENCRYPTED` and `DEK-Info: AES-256-CBC` headers. RSA
     * and EC keys only.
     */
    LEGACY_ENCRYPTED(true, setOf(KeyAlgorithm.RSA_2048, KeyAlgorithm.EC_P256));

    /** True when a key of [algorithm] can be written in this form. */
    fun supports(algorithm: KeyAlgorithm): Boolean = algorithm in algorithms
}
