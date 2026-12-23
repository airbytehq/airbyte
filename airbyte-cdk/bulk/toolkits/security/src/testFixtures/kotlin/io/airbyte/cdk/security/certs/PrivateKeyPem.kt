/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPrivateKey as JdkEcPrivateKey
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.EncryptedPrivateKeyInfo
import org.bouncycastle.asn1.pkcs.EncryptionScheme
import org.bouncycastle.asn1.pkcs.KeyDerivationFunc
import org.bouncycastle.asn1.pkcs.PBES2Parameters
import org.bouncycastle.asn1.pkcs.PBKDF2Params
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo

/** PEM text: base64 in lines of 64 characters between the BEGIN and END lines of [label]. */
internal object PemText {
    fun certificate(certificate: X509Certificate): String =
        block("CERTIFICATE", certificate.encoded)

    fun block(label: String, content: ByteArray, headers: List<String> = emptyList()): String {
        val text = StringBuilder("-----BEGIN $label-----\n")
        if (headers.isNotEmpty()) {
            headers.forEach { text.append(it).append('\n') }
            text.append('\n')
        }
        text.append(ENCODER.encodeToString(content)).append('\n')
        return text.append("-----END $label-----\n").toString()
    }

    private const val LINE_LENGTH = 64
    private val ENCODER = Base64.getMimeEncoder(LINE_LENGTH, byteArrayOf('\n'.code.toByte()))
}

/** The private key forms of [KeyFormat]. The ciphers and digests are those of the JDK. */
internal object PrivateKeyPem {
    fun pkcs8(key: TestKey): String = PemText.block("PRIVATE KEY", key.pair.private.encoded)

    /** PKCS#1 for an RSA key, SEC1 for an EC key. */
    fun traditional(key: TestKey): String =
        PemText.block(traditionalLabel(key), traditionalContent(key))

    fun pkcs8Encrypted(key: TestKey, passphrase: String): String {
        val salt = randomBytes(SALT_LENGTH)
        val vector = randomBytes(AES_BLOCK_LENGTH)
        val secret =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(
                    PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, AES_KEY_LENGTH * 8),
                )
                .encoded
        val parameters =
            PBES2Parameters(
                KeyDerivationFunc(
                    PKCSObjectIdentifiers.id_PBKDF2,
                    PBKDF2Params(
                        salt,
                        ITERATIONS,
                        AlgorithmIdentifier(
                            PKCSObjectIdentifiers.id_hmacWithSHA256,
                            DERNull.INSTANCE,
                        ),
                    ),
                ),
                EncryptionScheme(NISTObjectIdentifiers.id_aes256_CBC, DEROctetString(vector)),
            )
        val encrypted =
            EncryptedPrivateKeyInfo(
                AlgorithmIdentifier(PKCSObjectIdentifiers.id_PBES2, parameters),
                aesCbc(secret, vector, key.pair.private.encoded),
            )
        return PemText.block("ENCRYPTED PRIVATE KEY", encrypted.getEncoded(ASN1Encoding.DER))
    }

    /**
     * The form with `Proc-Type` and `DEK-Info` headers: the key is derived from the UTF-8 bytes of
     * the passphrase and the first eight bytes of the initialization vector with one round of MD5
     * per block, as the format defines it.
     */
    fun traditionalEncrypted(key: TestKey, passphrase: String): String {
        val vector = randomBytes(AES_BLOCK_LENGTH)
        val secret = legacyKey(passphrase.toByteArray(Charsets.UTF_8), vector.copyOf(8))
        return PemText.block(
            traditionalLabel(key),
            aesCbc(secret, vector, traditionalContent(key)),
            listOf(
                "Proc-Type: 4,ENCRYPTED",
                "DEK-Info: AES-256-CBC,${HexFormat.of().withUpperCase().formatHex(vector)}",
            ),
        )
    }

    private fun traditionalLabel(key: TestKey): String =
        when (key.algorithm) {
            KeyAlgorithm.RSA_2048 -> "RSA PRIVATE KEY"
            KeyAlgorithm.EC_P256 -> "EC PRIVATE KEY"
            KeyAlgorithm.ED25519 -> throw IllegalArgumentException("No such form for Ed25519")
        }

    private fun traditionalContent(key: TestKey): ByteArray {
        val structure =
            when (key.algorithm) {
                KeyAlgorithm.RSA_2048 ->
                    PrivateKeyInfo.getInstance(key.pair.private.encoded).parsePrivateKey()
                KeyAlgorithm.EC_P256 -> {
                    val private = key.pair.private as JdkEcPrivateKey
                    val public = SubjectPublicKeyInfo.getInstance(key.pair.public.encoded)
                    ECPrivateKey(
                        private.params.order.bitLength(),
                        private.s,
                        public.publicKeyData,
                        public.algorithm.parameters,
                    )
                }
                KeyAlgorithm.ED25519 -> throw IllegalArgumentException("No such form for Ed25519")
            }
        return structure.toASN1Primitive().getEncoded(ASN1Encoding.DER)
    }

    private fun legacyKey(passphrase: ByteArray, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("MD5")
        var block = ByteArray(0)
        var key = ByteArray(0)
        while (key.size < AES_KEY_LENGTH) {
            digest.update(block)
            digest.update(passphrase)
            block = digest.digest(salt)
            key += block
        }
        return key.copyOf(AES_KEY_LENGTH)
    }

    private fun aesCbc(key: ByteArray, vector: ByteArray, content: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(vector))
        return cipher.doFinal(content)
    }

    private fun randomBytes(length: Int): ByteArray = ByteArray(length).also(RANDOM::nextBytes)

    private const val SALT_LENGTH = 16
    private const val AES_BLOCK_LENGTH = 16
    private const val AES_KEY_LENGTH = 32
    private const val ITERATIONS = 2048
}
