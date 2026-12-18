/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.SystemErrorException
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.InvalidKeySpecException
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.EncryptedPrivateKeyInfo
import org.bouncycastle.asn1.pkcs.PKCS12PBEParams
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.generators.PKCS12ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.util.ScryptConfig
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfoBuilder
import org.bouncycastle.pkcs.jcajce.JcePKCSPBEOutputEncryptorBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.assertThrows

/**
 * What the tests of pasted key and certificate content share: PEM text in the forms that tools
 * write, built from DER bytes, and the assertions on errors. Nothing here uses the code under test.
 */
object PemTestSupport {
    /** Used as an instance by the tests too, so that no test registers a security provider. */
    val bouncyCastle = BouncyCastleProvider()

    private const val LINE_LENGTH = 64
    private const val MIN_SECRET_LINE = 8
    private const val P256_ORDER_BITS = 256

    /** A PEM block of [der] with 64 characters per line. */
    fun pem(label: String, der: ByteArray, headers: List<String> = emptyList()): String =
        buildString {
            append("-----BEGIN $label-----\n")
            headers.forEach { append(it).append('\n') }
            if (headers.isNotEmpty()) append('\n')
            Base64.getEncoder().encodeToString(der).chunked(LINE_LENGTH).forEach {
                append(it).append('\n')
            }
            append("-----END $label-----\n")
        }

    /** The bytes of the first block of [pem]. The block must have no header lines. */
    fun der(pem: String): ByteArray =
        Base64.getMimeDecoder()
            .decode(
                pem.substringAfter("-----BEGIN ")
                    .substringAfter("-----")
                    .substringBefore("-----END "),
            )

    /** The lines of [pem] that carry content: not blank and not a marker line. */
    fun bodyLines(pem: String): List<String> =
        pem.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("-----") }

    /** The key of an unencrypted `PRIVATE KEY` block, from the key factories of the JDK. */
    fun privateKey(pkcs8Pem: String): PrivateKey {
        val encoded = der(pkcs8Pem)
        for (algorithm in listOf("RSA", "EC", "Ed25519", "DSA")) {
            try {
                return KeyFactory.getInstance(algorithm)
                    .generatePrivate(PKCS8EncodedKeySpec(encoded))
            } catch (_: InvalidKeySpecException) {
                // Not this algorithm.
            }
        }
        throw IllegalArgumentException("not a PKCS#8 key of a known algorithm")
    }

    /** The PKCS#1 structure inside an RSA key in PKCS#8. */
    fun pkcs1(pkcs8: ByteArray): ByteArray =
        PrivateKeyInfo.getInstance(pkcs8).parsePrivateKey().toASN1Primitive().encoded

    /** The SEC1 structure of a P-256 key in PKCS#8, with the curve inside as OpenSSL writes it. */
    fun sec1(pkcs8: ByteArray, withCurve: Boolean = true): ByteArray {
        val info = PrivateKeyInfo.getInstance(pkcs8)
        val key = ECPrivateKey.getInstance(info.parsePrivateKey())
        val curve = if (withCurve) info.privateKeyAlgorithm.parameters else null
        return ECPrivateKey(P256_ORDER_BITS, key.key, key.publicKey, curve).encoded
    }

    /**
     * The SEC1 structure of an EC key without its curve.
     *
     * @param publicKey the public key whose point goes into the structure, as the tools write it,
     *   or null for a structure without a public point.
     * @param orderBits the size of the curve, which is the length of the private value.
     */
    fun sec1WithoutCurve(private: PrivateKey, publicKey: PublicKey?, orderBits: Int): ByteArray {
        val info = PrivateKeyInfo.getInstance(private.encoded)
        val key = ECPrivateKey.getInstance(info.parsePrivateKey())
        val point: DERBitString? = publicKey?.let {
            DERBitString(SubjectPublicKeyInfo.getInstance(it.encoded).publicKeyData.bytes)
        }
        return ECPrivateKey(orderBits, key.key, point, null).encoded
    }

    /**
     * The `ENCRYPTED PRIVATE KEY` block of [pem] with another description of its encryption. The
     * encrypted bytes stay as they are.
     */
    fun withEncryptionAlgorithm(
        pem: String,
        change: (AlgorithmIdentifier) -> AlgorithmIdentifier,
    ): String {
        val encrypted = EncryptedPrivateKeyInfo.getInstance(der(pem))
        return pem(
            "ENCRYPTED PRIVATE KEY",
            EncryptedPrivateKeyInfo(change(encrypted.encryptionAlgorithm), encrypted.encryptedData)
                .encoded,
        )
    }

    /** The content of the `EC PARAMETERS` block that goes with an EC key in PKCS#8. */
    fun ecParameters(pkcs8: ByteArray): ByteArray =
        PrivateKeyInfo.getInstance(pkcs8).privateKeyAlgorithm.parameters.toASN1Primitive().encoded

    /** The traditional structure of a DSA key in PKCS#8: version, p, q, g, y, x. */
    fun traditionalDsa(pkcs8: ByteArray, y: BigInteger): ByteArray {
        val info = PrivateKeyInfo.getInstance(pkcs8)
        val parameters = ASN1Sequence.getInstance(info.privateKeyAlgorithm.parameters)
        val vector = ASN1EncodableVector()
        vector.add(ASN1Integer(0))
        parameters.forEach { vector.add(it) }
        vector.add(ASN1Integer(y))
        vector.add(ASN1Integer.getInstance(info.parsePrivateKey()))
        return DERSequence(vector).encoded
    }

    /** An `ENCRYPTED PRIVATE KEY` block: PBES2 with AES-256-CBC and the given PBKDF2 function. */
    fun encryptPkcs8(
        pkcs8: ByteArray,
        passphrase: CharArray,
        prf: AlgorithmIdentifier = PKCS8Generator.PRF_HMACSHA256,
        cipher: ASN1ObjectIdentifier = PKCS8Generator.AES_256_CBC,
    ): String {
        val builder =
            JceOpenSSLPKCS8EncryptorBuilder(cipher)
                .setProvider(bouncyCastle)
                .setPassword(passphrase)
        // The PKCS#12 schemes have no PBKDF2 function to choose.
        if (cipher == PKCS8Generator.AES_256_CBC) builder.setPRF(prf)
        val encrypted =
            PKCS8EncryptedPrivateKeyInfoBuilder(PrivateKeyInfo.getInstance(pkcs8))
                .build(builder.build())
        return pem("ENCRYPTED PRIVATE KEY", encrypted.encoded)
    }

    /**
     * An `ENCRYPTED PRIVATE KEY` block: PBES2 with scrypt and AES-256-CBC, as `openssl pkcs8 -topk8
     * -scrypt` writes it. The defaults are the scrypt parameters of that command.
     */
    fun encryptPkcs8Scrypt(
        pkcs8: ByteArray,
        passphrase: CharArray,
        costParameter: Int = SCRYPT_COST,
        blockSize: Int = SCRYPT_BLOCK_SIZE,
    ): String {
        val encryptor =
            JcePKCSPBEOutputEncryptorBuilder(
                    ScryptConfig.Builder(costParameter, blockSize, 1).build(),
                    PKCS8Generator.AES_256_CBC,
                )
                .setProvider(bouncyCastle)
                .build(passphrase)
        val encrypted =
            PKCS8EncryptedPrivateKeyInfoBuilder(PrivateKeyInfo.getInstance(pkcs8)).build(encryptor)
        return pem("ENCRYPTED PRIVATE KEY", encrypted.encoded)
    }

    const val SCRYPT_COST = 16384
    const val SCRYPT_BLOCK_SIZE = 8

    /**
     * An `ENCRYPTED PRIVATE KEY` block of the PKCS#12 scheme with SHA-1 and three-key triple DES,
     * built from its parts and not with the encryptor of the library, so that the bytes of the
     * passphrase are the ones this function chooses. The key derivation of PKCS#12 takes the
     * passphrase as 16-bit units. Here each byte of the UTF-8 form of [passphrase] is one unit,
     * which is how LibreSSL and the OpenSSL versions before 1.1.0 write such a key. The library,
     * and OpenSSL from 1.1.0, take each character as one unit.
     */
    fun encryptPkcs12SchemeFromUtf8Bytes(pkcs8: ByteArray, passphrase: String): String {
        val salt = ByteArray(PKCS12_SALT_BYTES).also(SecureRandom()::nextBytes)
        val utf8: ByteArray = passphrase.toByteArray(StandardCharsets.UTF_8)
        // Big-endian units, and the unit of zero that ends the text.
        val units = ByteArray(2 * utf8.size + 2)
        utf8.forEachIndexed { index, byte -> units[2 * index + 1] = byte }
        val generator = PKCS12ParametersGenerator(SHA1Digest())
        generator.init(units, salt, PKCS12_ITERATIONS)
        val derived =
            generator.generateDerivedParameters(TRIPLE_DES_KEY_BITS, TRIPLE_DES_BLOCK_BITS)
                as ParametersWithIV
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec((derived.parameters as KeyParameter).key, "DESede"),
            IvParameterSpec(derived.iv),
        )
        val algorithm =
            AlgorithmIdentifier(
                PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC,
                PKCS12PBEParams(salt, PKCS12_ITERATIONS),
            )
        return pem(
            "ENCRYPTED PRIVATE KEY",
            EncryptedPrivateKeyInfo(algorithm, cipher.doFinal(pkcs8)).encoded,
        )
    }

    private const val PKCS12_SALT_BYTES = 8
    private const val PKCS12_ITERATIONS = 2048
    private const val TRIPLE_DES_KEY_BITS = 192
    private const val TRIPLE_DES_BLOCK_BITS = 64

    /** A block encrypted the way `openssl rsa -aes256 -traditional` does it. */
    fun encryptLegacy(label: String, der: ByteArray, passphrase: CharArray): String {
        val encryptor =
            JcePEMEncryptorBuilder("AES-256-CBC").setProvider(bouncyCastle).build(passphrase)
        val encrypted = encryptor.encrypt(der)
        val iv = encryptor.iv.joinToString("") { "%02X".format(it) }
        return pem(
            label,
            encrypted,
            listOf("Proc-Type: 4,ENCRYPTED", "DEK-Info: ${encryptor.algorithm},$iv"),
        )
    }

    /**
     * The passphrase as OpenSSL uses it: the UTF-8 bytes of the text, one char per byte, for the
     * schemes in which BouncyCastle takes the low byte of each char.
     */
    fun utf8Passphrase(passphrase: String): CharArray =
        passphrase
            .toByteArray(StandardCharsets.UTF_8)
            .map { (it.toInt() and 0xFF).toChar() }
            .toCharArray()

    /** True when [key] makes signatures that [publicKey] verifies. */
    fun isPair(key: PrivateKey, publicKey: PublicKey): Boolean {
        val algorithm =
            when (key.algorithm) {
                "RSA" -> "SHA256withRSA"
                "EC" -> "SHA256withECDSA"
                "DSA" -> "SHA256withDSA"
                else -> "Ed25519"
            }
        val message = "message".toByteArray(StandardCharsets.UTF_8)
        val signature =
            Signature.getInstance(algorithm).run {
                initSign(key)
                update(message)
                sign()
            }
        return Signature.getInstance(algorithm).run {
            initVerify(publicKey)
            update(message)
            verify(signature)
        }
    }

    /**
     * Runs [block], which must end with a configuration error with exactly [message]. The error
     * must have no cause, and must not show any content line of [inputs] or any of [secrets].
     */
    fun assertConfigError(
        message: String,
        inputs: List<String> = emptyList(),
        secrets: List<String> = emptyList(),
        block: () -> Unit,
    ): ConfigErrorException {
        val error = assertThrows<ConfigErrorException> { block() }
        assertEquals(message, error.message)
        assertNull(error.cause, "the error must not carry the exception of a parser")
        assertNothingShown(error.message!!, inputs, secrets)
        assertNothingShown(error.toString(), inputs, secrets)
        assertNothingShown(error.stackTraceToString(), inputs, secrets)
        return error
    }

    /**
     * Runs [block], which must end with a system error with exactly [message]. Its cause, when
     * [cause] is given, is of that type and has no cause itself; without [cause] the error has no
     * cause. Nothing that the error prints shows a content line of [inputs].
     */
    fun assertSystemError(
        message: String,
        inputs: List<String> = emptyList(),
        cause: Class<out Throwable>? = null,
        block: () -> Unit,
    ): SystemErrorException {
        val error = assertThrows<SystemErrorException> { block() }
        assertEquals(message, error.message)
        if (cause == null) {
            assertNull(error.cause)
        } else {
            assertTrue(cause.isInstance(error.cause), "the cause is ${error.cause}")
            assertNull(error.cause!!.cause, "the cause must not carry another exception")
        }
        assertNothingShown(error.stackTraceToString(), inputs)
        return error
    }

    /** Fails when [text] shows a content line of [inputs] or one of [secrets]. */
    fun assertNothingShown(
        text: String,
        inputs: List<String>,
        secrets: List<String> = emptyList(),
    ) {
        for (input in inputs) {
            val lines = bodyLines(input)
            assertTrue(lines.isNotEmpty(), "an input without content lines proves nothing")
            for (line in lines) {
                if (line.length < MIN_SECRET_LINE) continue
                assertFalse(text.contains(line), "the text shows a line of the pasted content")
            }
        }
        for (secret in secrets) {
            assertFalse(text.contains(secret), "the text shows a passphrase or a password")
        }
    }
}
