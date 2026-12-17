/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.security.pem.PemCertificates
import io.airbyte.cdk.security.pem.PemErrors
import io.airbyte.cdk.security.pem.PemPrivateKeys
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.X509Certificate

/**
 * A client private key with its certificate chain.
 *
 * Built from the PEM content of a certificate setting and of a key setting. The functions give the
 * identity as a PKCS12 key store: in memory, or as an owner-only file for a driver that only takes
 * a path.
 *
 * Rules a caller must know:
 * - The first certificate must be the one of the private key. The certificates after it must be the
 *   chain of its issuers in order: each one has the subject that the certificate before it names as
 *   its issuer, and the key that made the signature of that certificate. The whole chain is stored.
 *   Whether a certificate is valid now, and whether a server trusts the chain, is not checked.
 * - The key passphrase decrypts the pasted key and has no other use. The password of a key store
 *   file is always generated, and the key entry has the same password as the store.
 * - The private key leaves memory only inside a key store file that a generated password protects.
 * - The same identity, alias and suffix give the same file, with the same password, again.
 */
class ClientIdentity
private constructor(
    /** The private key, from the key factories of the JDK. */
    val privateKey: PrivateKey,
    /** The certificate of the key, followed by the certificates of its issuers. */
    val certificateChain: List<X509Certificate>,
    private val keySetting: String,
) {
    companion object {
        private const val STORE_KIND = "client-identity"
        private val PROBE = "airbyte".toByteArray(StandardCharsets.US_ASCII)

        /** The signature algorithm that proves the possession of a key of each algorithm. */
        private val SIGNATURES =
            mapOf(
                "RSA" to "SHA256withRSA",
                "EC" to "SHA256withECDSA",
                "EdDSA" to "Ed25519",
                "Ed25519" to "Ed25519",
                "DSA" to "SHA256withDSA",
            )

        /**
         * The identity of [certificatePem] and [keyPem]. See [PemCertificates.parse] and
         * [PemPrivateKeys.parse] for what is read; content after the last certificate that is not a
         * certificate is refused.
         *
         * @param certificateSetting the title of the certificate setting; used in messages.
         * @param keySetting the title of the key setting; used in messages.
         * @param keyPassphrase the passphrase of an encrypted key. The caller keeps ownership of
         *   the array and can clear it after the call.
         * @param keyPassphraseSetting the title of the passphrase setting; used in messages.
         * @throws ConfigErrorException when the certificates or the key cannot be read, when the
         *   key does not belong to the first certificate, or when the certificates are not a chain.
         */
        fun fromPem(
            certificatePem: String,
            certificateSetting: String,
            keyPem: String,
            keySetting: String,
            keyPassphrase: CharArray? = null,
            keyPassphraseSetting: String? = null,
        ): ClientIdentity {
            val chain = PemCertificates.parse(certificatePem, certificateSetting)
            val key = PemPrivateKeys.parse(keyPem, keySetting, keyPassphrase, keyPassphraseSetting)
            if (!belongsTo(key, chain.first().publicKey)) {
                throw PemErrors.keyDoesNotBelong(keySetting, certificateSetting)
            }
            val ordered =
                chain.zipWithNext().all { (certificate, issuer) ->
                    certificate.issuerX500Principal == issuer.subjectX500Principal &&
                        signed(certificate, issuer)
                }
            if (!ordered) throw PemErrors.notAChain(certificateSetting)
            return ClientIdentity(key, chain, keySetting)
        }

        /** True when the key of [issuer] made the signature of [certificate]. */
        private fun signed(certificate: X509Certificate, issuer: X509Certificate): Boolean =
            try {
                certificate.verify(issuer.publicKey)
                true
            } catch (_: GeneralSecurityException) {
                false
            }

        /** True when a signature made with [key] verifies with [publicKey]. */
        private fun belongsTo(key: PrivateKey, publicKey: PublicKey): Boolean {
            val algorithm = SIGNATURES[key.algorithm] ?: return false
            return try {
                val signature =
                    Signature.getInstance(algorithm).run {
                        initSign(key)
                        update(PROBE)
                        sign()
                    }
                Signature.getInstance(algorithm).run {
                    initVerify(publicKey)
                    update(PROBE)
                    verify(signature)
                }
            } catch (_: GeneralSecurityException) {
                // The two keys are of different algorithms or of different parameters.
                false
            }
        }
    }

    /**
     * In-memory PKCS12 key store with one key entry.
     *
     * @param alias the name of the entry.
     * @param entryPassword the password that protects the key inside the store.
     */
    fun toKeyStore(alias: String, entryPassword: CharArray): KeyStore =
        MaterialSupport.newKeyStore().also {
            it.setKeyEntry(alias, privateKey, entryPassword, certificateChain.toTypedArray())
        }

    /**
     * PKCS12 key store file with a generated password. [alias] and [suffix] exist because some
     * drivers select the entry by a fixed alias and the store type by the file suffix; the
     * connector passes what its driver needs.
     *
     * @throws SystemErrorException when the file cannot be written.
     */
    fun toKeyStoreFile(
        alias: String = "client",
        files: PrivateMaterialFiles = PrivateMaterialFiles.process,
        suffix: String = ".p12",
    ): KeyStoreFile =
        files.reuse(digest(alias, suffix), KeyStoreFile::path) {
            val password = GeneratedSecret.generate()
            val chars = password.reveal().toCharArray()
            val bytes = MaterialSupport.serialize(toKeyStore(alias, chars), chars)
            val path = files.write(STORE_KIND, suffix, bytes, keySetting)
            KeyStoreFile(path, MaterialSupport.PKCS12, password)
        }

    override fun toString(): String =
        "ClientIdentity(algorithm=${privateKey.algorithm}, chain=${certificateChain.size})"

    /**
     * The certificates stand for the whole identity: the private key is the one of the first
     * certificate, so it does not have to be part of the digest.
     */
    private fun digest(alias: String, suffix: String): String =
        MaterialSupport.digest(STORE_KIND, alias, suffix, certificateChain.map { it.encoded })
}
