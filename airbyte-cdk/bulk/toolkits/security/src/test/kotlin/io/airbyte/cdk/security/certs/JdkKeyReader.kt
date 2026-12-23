/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.InvalidKeySpecException
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Cipher
import javax.crypto.EncryptedPrivateKeyInfo
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PBEParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Reads the PEM private key forms with the JDK alone, as a second implementation next to the one
 * that wrote them. PKCS#1 and SEC1 content is wrapped in a PKCS#8 structure, which is the form the
 * JDK key factories take.
 */
internal object JdkKeyReader {
    class PemBlock(val label: String, val headers: Map<String, String>, val content: ByteArray)

    fun block(pem: String): PemBlock {
        val lines = pem.trim().lines()
        val label = lines.first().removePrefix("-----BEGIN ").removeSuffix("-----")
        check(lines.last() == "-----END $label-----") { "Unexpected last line" }
        val body = lines.subList(1, lines.size - 1)
        val headers =
            body
                .takeWhile { it.isNotEmpty() && ':' in it }
                .associate { it.substringBefore(": ") to it.substringAfter(": ") }
        val base64 = body.drop(if (headers.isEmpty()) 0 else headers.size + 1).joinToString("")
        return PemBlock(label, headers, Base64.getDecoder().decode(base64))
    }

    fun read(pem: String, passphrase: String? = null): PrivateKey {
        val block = block(pem)
        return when (block.label) {
            "PRIVATE KEY" -> pkcs8(block.content)
            "ENCRYPTED PRIVATE KEY" -> pkcs8(decryptPkcs8(block.content, passphrase!!))
            "RSA PRIVATE KEY" -> pkcs8(wrap(RSA_ALGORITHM, legacyContent(block, passphrase)))
            "EC PRIVATE KEY" -> pkcs8(wrap(EC_P256_ALGORITHM, legacyContent(block, passphrase)))
            else -> throw IllegalArgumentException("Unexpected label ${block.label}")
        }
    }

    private fun pkcs8(der: ByteArray): PrivateKey {
        val spec = PKCS8EncodedKeySpec(der)
        val failures = mutableListOf<Exception>()
        for (algorithm in listOf("RSA", "EC", "Ed25519")) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec)
            } catch (e: InvalidKeySpecException) {
                failures += e
            }
        }
        throw IllegalArgumentException("No JDK key factory reads this key: $failures")
    }

    private fun decryptPkcs8(der: ByteArray, passphrase: String): ByteArray {
        val info = EncryptedPrivateKeyInfo(der)
        // The JDK decodes the PBES2 parameters and names the scheme. Its own key factory for the
        // scheme takes ASCII passphrases only, so the key is derived with its PBKDF2 factory,
        // which uses the UTF-8 bytes of the passphrase.
        check(info.algParameters.toString() == "PBEWithHmacSHA256AndAES_256") {
            "Unexpected scheme ${info.algParameters}"
        }
        val parameters = info.algParameters.getParameterSpec(PBEParameterSpec::class.java)
        val key =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(
                    PBEKeySpec(
                        passphrase.toCharArray(),
                        parameters.salt,
                        parameters.iterationCount,
                        AES_256_BITS,
                    ),
                )
                .encoded
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), parameters.parameterSpec)
        return cipher.doFinal(info.encryptedData)
    }

    private fun legacyContent(block: PemBlock, passphrase: String?): ByteArray {
        if (block.headers.isEmpty()) return block.content
        check(block.headers["Proc-Type"] == "4,ENCRYPTED") { "Unexpected Proc-Type" }
        val (cipherName, vectorHex) = block.headers.getValue("DEK-Info").split(",")
        check(cipherName == "AES-256-CBC") { "Unexpected cipher $cipherName" }
        val vector = HexFormat.of().parseHex(vectorHex)
        val digest = MessageDigest.getInstance("MD5")
        val secret = passphrase!!.toByteArray(Charsets.UTF_8)
        val salt = vector.copyOf(8)
        val first = digest.digest(secret + salt)
        val second = digest.digest(first + secret + salt)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(first + second, "AES"),
            IvParameterSpec(vector),
        )
        return cipher.doFinal(block.content)
    }

    /** `PrivateKeyInfo ::= SEQUENCE { version 0, algorithm, privateKey OCTET STRING }`. */
    private fun wrap(algorithm: ByteArray, key: ByteArray): ByteArray =
        der(SEQUENCE, byteArrayOf(INTEGER, 1, 0) + algorithm + der(OCTET_STRING, key))

    private fun der(tag: Byte, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag.toInt())
        when {
            content.size < 0x80 -> out.write(content.size)
            content.size < 0x100 -> out.write(byteArrayOf(0x81.toByte(), content.size.toByte()))
            else ->
                out.write(
                    byteArrayOf(
                        0x82.toByte(),
                        (content.size shr 8).toByte(),
                        content.size.toByte(),
                    ),
                )
        }
        out.write(content)
        return out.toByteArray()
    }

    private const val AES_256_BITS = 256
    private const val INTEGER: Byte = 0x02
    private const val OCTET_STRING: Byte = 0x04
    private const val SEQUENCE: Byte = 0x30

    /** `SEQUENCE { OID 1.2.840.113549.1.1.1 (rsaEncryption), NULL }`. */
    private val RSA_ALGORITHM: ByteArray = HexFormat.of().parseHex("300d06092a864886f70d0101010500")

    /** `SEQUENCE { OID 1.2.840.10045.2.1 (ecPublicKey), OID 1.2.840.10045.3.1.7 (prime256v1) }`. */
    private val EC_P256_ALGORITHM: ByteArray =
        HexFormat.of().parseHex("301306072a8648ce3d020106082a8648ce3d030107")
}
