/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException
import java.io.StringReader
import java.math.BigInteger
import java.nio.CharBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Provider
import java.security.ProviderException
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.misc.MiscObjectIdentifiers
import org.bouncycastle.asn1.misc.ScryptParams
import org.bouncycastle.asn1.pkcs.PBES2Parameters
import org.bouncycastle.asn1.pkcs.PBKDF2Params
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.math.ec.FixedPointCombMultiplier
import org.bouncycastle.openssl.EncryptionException
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.operator.InputDecryptor
import org.bouncycastle.operator.InputDecryptorProvider
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo

/**
 * Reads a private key from pasted PEM content.
 *
 * Rules a caller must know:
 * - The first private key block of the content is read. Other blocks, such as a certificate or EC
 *   parameters, and text around the blocks are skipped.
 * - The passphrase only decrypts the pasted key. A key that is not encrypted is read whether or not
 *   a passphrase is given.
 * - Tools do not agree on the bytes of a passphrase that has characters outside ASCII. Such a
 *   passphrase is tried in a second way, as its UTF-8 bytes, for the kinds of encryption in which
 *   the first way is not UTF-8: the encryption of OpenSSL with a `DEK-Info` line, and the PKCS#8
 *   schemes other than PBES2 with scrypt or with PBKDF2 and a function other than HMAC-SHA1. For
 *   these other schemes the first way is UTF-8 already, and one passphrase is tried.
 * - An encrypted key whose cipher or key derivation the reader does not have is refused with a
 *   message that says so. It is not reported as a wrong passphrase. The same holds for a key whose
 *   scrypt parameters (N, r, p) need more than 64 MiB of memory or more work than N × r × p = 2^22:
 *   the key derivation takes that memory from the heap of the connector and that time from the
 *   operation, and the parameters come from the pasted key.
 * - A key whose iteration count (PBKDF2, or a PKCS#12 scheme) is above 10,000,000 is refused in the
 *   same way. This limit is the one of the BouncyCastle version that derives the key; the reader
 *   has no limit of its own for it, and a test of this module fails if the library stops refusing
 *   such a key. OpenSSL writes 2048 iterations by default. The encryption of OpenSSL with a
 *   `DEK-Info` line has no iteration count.
 * - A SEC1 key without its curve takes the curve from the `EC PARAMETERS` block before it. When the
 *   key contains its public point, which the tools write by default, the reader computes the point
 *   from the private value on that curve and refuses a block that gives another point. A key
 *   without its public point is only checked against the size of the curve: nothing else in such a
 *   key depends on the curve.
 * - The returned key comes from the key factories of the JDK, so it works with the JDK's key stores
 *   and TLS implementation.
 * - An OpenSSH-format key (`BEGIN OPENSSH PRIVATE KEY`) is refused with a message that names the
 *   format.
 * - No message contains a part of the content or of the passphrase.
 */
object PemPrivateKeys {
    private const val PRIVATE_KEY = "PRIVATE KEY"
    private const val OPENSSH = "OPENSSH PRIVATE KEY"
    private const val EC_PARAMETERS = "EC PARAMETERS"
    private const val EC = "EC"
    private const val ASCII_LIMIT = 0x80
    private const val BYTE_MASK = 0xFF
    private val PROBE = byteArrayOf(1)
    private const val SCRYPT_BLOCK_BYTES = 128L
    private const val INT_BITS = 31

    /**
     * 64 MiB. The scrypt parameters that OpenSSL writes by default (N = 16384, r = 8, p = 1) need
     * 16 MiB. OpenSSL itself reads and writes a PKCS#8 key with scrypt only when the derivation
     * needs at most 32 MiB, unless it was built with another limit (`SCRYPT_MAX_MEM`).
     */
    internal const val MAXIMUM_SCRYPT_MEMORY = 64L * 1024 * 1024

    /**
     * N × r × p = 2^22: 32 times the work of the parameters that OpenSSL writes by default, which
     * is 2^17. The time of the key derivation grows with this product.
     */
    internal const val MAXIMUM_SCRYPT_WORK = 1L shl 22
    private val SUPPORTED_LABELS =
        setOf(
            PRIVATE_KEY,
            "ENCRYPTED PRIVATE KEY",
            "RSA PRIVATE KEY",
            "EC PRIVATE KEY",
            "DSA PRIVATE KEY",
        )

    /** The key factory of the JDK for each supported algorithm identifier. */
    private val KEY_FACTORIES =
        mapOf(
            PKCSObjectIdentifiers.rsaEncryption to "RSA",
            X9ObjectIdentifiers.id_ecPublicKey to EC,
            EdECObjectIdentifiers.id_Ed25519 to "Ed25519",
            X9ObjectIdentifiers.id_dsa to "DSA",
        )

    /**
     * Decrypts with BouncyCastle as an instance. The provider is not registered with
     * `java.security.Security`, so the JVM's list of providers stays as it is.
     */
    private val bouncyCastle: Provider by lazy { BouncyCastleProvider() }

    /**
     * Reads one private key: PKCS#8 (`BEGIN PRIVATE KEY`), PKCS#1 RSA (`BEGIN RSA PRIVATE KEY`),
     * SEC1 EC (`BEGIN EC PRIVATE KEY`, with or without a parameters block), DSA; unencrypted,
     * PKCS#8-encrypted (`BEGIN ENCRYPTED PRIVATE KEY`) or OpenSSL-legacy-encrypted (`Proc-Type:
     * 4,ENCRYPTED`). Algorithms: RSA, EC, Ed25519, DSA.
     *
     * @param setting the title of the key setting, as the user sees it; used in messages.
     * @param passphrase the passphrase of an encrypted key. The caller keeps ownership of the array
     *   and can clear it after the call.
     * @param passphraseSetting the title of the passphrase setting, used in messages.
     * @throws ConfigErrorException when there is no key, the key cannot be read, its format,
     *   algorithm or encryption is not supported, the passphrase is missing or does not open it, or
     *   an `EC PARAMETERS` block does not belong to the key.
     */
    fun parse(
        pem: String,
        setting: String,
        passphrase: CharArray? = null,
        passphraseSetting: String? = null,
    ): PrivateKey {
        val blocks = PemBlocks.scan(pem).blocks
        val position = blocks.indexOfFirst { it.label.endsWith(PRIVATE_KEY) }
        if (position < 0) throw PemErrors.noPrivateKey(setting)
        val block = blocks[position]
        if (block.label == OPENSSH) throw PemErrors.openSshKeyFormat(setting)
        if (block.label !in SUPPORTED_LABELS) throw PemErrors.unsupportedKeyFormat(setting)
        if (block.decode() == null) throw PemErrors.unreadablePrivateKey(setting)

        val info: PrivateKeyInfo =
            when (val parsed = read(block)) {
                is PrivateKeyInfo -> parsed
                is PEMKeyPair -> parsed.privateKeyInfo
                is PEMEncryptedKeyPair ->
                    decrypt(setting, passphrase, passphraseSetting, utf8BytesToo = true) {
                        val decryptor =
                            JcePEMDecryptorProviderBuilder().setProvider(bouncyCastle).build(it)
                        try {
                            parsed.decryptKeyPair(decryptor).privateKeyInfo
                        } catch (e: EncryptionException) {
                            // With a cause: the cipher ran and refused the result. Without one:
                            // there is no cipher of the name in the DEK-Info line.
                            throw if (e.cause == null) UnsupportedEncryption() else e
                        }
                    }
                is PKCS8EncryptedPrivateKeyInfo ->
                    decrypt(
                        setting,
                        passphrase,
                        passphraseSetting,
                        utf8BytesToo = !readsUtf8(parsed.encryptionAlgorithm),
                    ) {
                        parsed.decryptPrivateKeyInfo(decryptor(parsed.encryptionAlgorithm, it))
                    }
                else -> throw PemErrors.unreadablePrivateKey(setting)
            }
        return toPrivateKey(withCurve(info, blocks.take(position), setting), setting)
    }

    /** The encryption of a key names a cipher or a key derivation that the reader does not have. */
    private class UnsupportedEncryption : RuntimeException(null, null, false, false)

    /**
     * Derives the key of [algorithm] from [passphrase] and sets up the cipher. Whatever fails here
     * does not depend on the passphrase: every passphrase gives a key.
     */
    private fun decryptor(
        algorithm: AlgorithmIdentifier,
        passphrase: CharArray,
    ): InputDecryptorProvider {
        if (!withinScryptLimits(algorithm)) throw UnsupportedEncryption()
        val decryptor: InputDecryptor =
            try {
                JceOpenSSLPKCS8DecryptorProviderBuilder()
                    .setProvider(bouncyCastle)
                    .build(passphrase)
                    .get(algorithm)
            } catch (_: Exception) {
                throw UnsupportedEncryption()
            }
        return InputDecryptorProvider { decryptor }
    }

    /**
     * False when the key derivation of [algorithm] is scrypt and its parameters are outside the
     * limits of [withinScryptLimits]. True for another key derivation, and for parameters that
     * cannot be read, which the decryption then refuses.
     */
    private fun withinScryptLimits(algorithm: AlgorithmIdentifier): Boolean {
        val parameters: ScryptParams? =
            try {
                algorithm
                    .takeIf { it.algorithm == PKCSObjectIdentifiers.id_PBES2 }
                    ?.let { PBES2Parameters.getInstance(it.parameters).keyDerivationFunc }
                    ?.takeIf { it.algorithm == MiscObjectIdentifiers.id_scrypt }
                    ?.let { ScryptParams.getInstance(it.parameters) }
            } catch (_: Exception) {
                null
            }
        return parameters == null ||
            withinScryptLimits(
                parameters.costParameter,
                parameters.blockSize,
                parameters.parallelizationParameter,
            )
    }

    /**
     * True when a scrypt key derivation with the cost parameter N, the block size r and the
     * parallelization parameter p stays inside both limits of the reader:
     * - memory: 128 × r × N bytes for the mixing buffer and 128 × r × p bytes for the blocks that
     *   are mixed, together at most [MAXIMUM_SCRYPT_MEMORY];
     * - work: N × r × p at most [MAXIMUM_SCRYPT_WORK].
     *
     * The three values come from the pasted key. A value that is missing, not positive or larger
     * than an `Int` is outside the limits, and so is a product that does not fit a `Long`.
     */
    internal fun withinScryptLimits(
        costParameter: BigInteger?,
        blockSize: BigInteger?,
        parallelization: BigInteger?,
    ): Boolean {
        val (n: Long, r: Long, p: Long) =
            listOf(costParameter, blockSize, parallelization).map { value ->
                if (value == null || value.signum() <= 0 || value.bitLength() > INT_BITS) {
                    return false
                }
                value.toLong()
            }
        return try {
            val memory: Long =
                Math.multiplyExact(SCRYPT_BLOCK_BYTES, Math.multiplyExact(r, Math.addExact(n, p)))
            val work: Long = Math.multiplyExact(Math.multiplyExact(n, r), p)
            memory <= MAXIMUM_SCRYPT_MEMORY && work <= MAXIMUM_SCRYPT_WORK
        } catch (_: ArithmeticException) {
            false
        }
    }

    /**
     * True when the PKCS#8 decryption turns the passphrase into its UTF-8 bytes: PBES2 with scrypt,
     * or with PBKDF2 and a function other than HMAC-SHA1. The other schemes take the low byte of
     * each char, or the chars as they are.
     */
    private fun readsUtf8(algorithm: AlgorithmIdentifier): Boolean =
        try {
            if (algorithm.algorithm != PKCSObjectIdentifiers.id_PBES2) {
                false
            } else {
                val derivation = PBES2Parameters.getInstance(algorithm.parameters).keyDerivationFunc
                when (derivation.algorithm) {
                    MiscObjectIdentifiers.id_scrypt -> true
                    PKCSObjectIdentifiers.id_PBKDF2 -> {
                        val function = PBKDF2Params.getInstance(derivation.parameters).prf
                        function != null &&
                            function.algorithm != PKCSObjectIdentifiers.id_hmacWithSHA1
                    }
                    else -> false
                }
            }
        } catch (_: Exception) {
            false
        }

    /** The object that BouncyCastle reads from [block], or null. The exception is dropped. */
    private fun read(block: PemBlock): Any? =
        try {
            PEMParser(StringReader(block.normalized())).use { it.readObject() }
        } catch (_: Exception) {
            null
        }

    /**
     * Runs [attempt] with the passphrase. With [utf8BytesToo], a passphrase with characters outside
     * ASCII is tried in the two ways that tools turn it into bytes: as it is, and as its UTF-8
     * bytes.
     */
    private fun decrypt(
        setting: String,
        passphrase: CharArray?,
        passphraseSetting: String?,
        utf8BytesToo: Boolean,
        attempt: (CharArray) -> PrivateKeyInfo,
    ): PrivateKeyInfo {
        if (passphrase == null || passphrase.isEmpty()) {
            throw PemErrors.encryptedKey(setting, passphraseSetting)
        }
        val candidates = mutableListOf(passphrase.copyOf())
        if (utf8BytesToo && passphrase.any { it.code >= ASCII_LIMIT }) {
            candidates += utf8BytesAsChars(passphrase)
        }
        try {
            for (candidate in candidates) {
                try {
                    return attempt(candidate)
                } catch (_: UnsupportedEncryption) {
                    throw PemErrors.unsupportedKeyEncryption(setting)
                } catch (_: Exception) {
                    // A wrong passphrase and a damaged key cannot be told apart. Try the next.
                }
            }
        } finally {
            candidates.forEach { it.fill('\u0000') }
        }
        throw PemErrors.wrongPassphrase(setting, passphraseSetting)
    }

    /** One char per UTF-8 byte of [passphrase], for the schemes that use the low byte of a char. */
    private fun utf8BytesAsChars(passphrase: CharArray): CharArray {
        val buffer = Charsets.UTF_8.encode(CharBuffer.wrap(passphrase))
        val chars =
            CharArray(buffer.remaining()) { (buffer.get(it).toInt() and BYTE_MASK).toChar() }
        if (buffer.hasArray()) buffer.array().fill(0)
        return chars
    }

    /**
     * A SEC1 key can leave out its curve when an `EC PARAMETERS` block before it names the curve.
     * This puts the curve of that block into the key, unless the block does not belong to the key.
     */
    private fun withCurve(
        info: PrivateKeyInfo,
        blocksBefore: List<PemBlock>,
        setting: String,
    ): PrivateKeyInfo {
        val algorithm = info.privateKeyAlgorithm
        if (algorithm.algorithm != X9ObjectIdentifiers.id_ecPublicKey) return info
        if (algorithm.parameters != null) return info
        val parameters = blocksBefore.lastOrNull { it.label == EC_PARAMETERS }?.decode()
        val curve: ASN1Primitive
        val key: ECPrivateKey
        try {
            curve = ASN1Primitive.fromByteArray(parameters ?: return info)
            key = ECPrivateKey.getInstance(info.parsePrivateKey())
        } catch (_: Exception) {
            return info
        }
        if (!fits(curve, key)) throw PemErrors.ecParametersDoNotFit(setting)
        return try {
            PrivateKeyInfo(AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, curve), key)
        } catch (_: Exception) {
            info
        }
    }

    /**
     * False when [key] cannot be a key on [curve]: its private value is outside the range of the
     * curve, or the public point inside the key is not the point that the private value gives on
     * the curve. A curve that is not given by name, or by a name without a known curve, is not
     * checked here; the key factory decides about it.
     */
    private fun fits(curve: ASN1Primitive, key: ECPrivateKey): Boolean {
        val named =
            (curve as? ASN1ObjectIdentifier)?.let(ECNamedCurveTable::getByOID) ?: return true
        return try {
            val value = key.key
            if (value.signum() <= 0 || value >= named.n) return false
            val publicPoint = key.publicKey?.bytes ?: return true
            named.curve.decodePoint(publicPoint) ==
                FixedPointCombMultiplier().multiply(named.g, value)
        } catch (_: RuntimeException) {
            // The bytes are not a point of this curve.
            false
        }
    }

    private fun toPrivateKey(info: PrivateKeyInfo, setting: String): PrivateKey {
        val algorithm =
            KEY_FACTORIES[info.privateKeyAlgorithm.algorithm]
                ?: throw PemErrors.unsupportedKeyAlgorithm(setting)
        val encoded =
            try {
                info.encoded
            } catch (_: Exception) {
                throw PemErrors.unreadablePrivateKey(setting)
            }
        val key =
            try {
                KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(encoded))
            } catch (_: GeneralSecurityException) {
                // The structure was read, so what the JDK refuses here is the kind of key: for an
                // EC key, its curve.
                throw if (algorithm == EC) {
                    PemErrors.unsupportedKeyAlgorithm(setting)
                } else {
                    PemErrors.unreadablePrivateKey(setting)
                }
            } finally {
                encoded.fill(0)
            }
        if (algorithm == EC && !signs(key)) throw PemErrors.unsupportedKeyAlgorithm(setting)
        return key
    }

    /**
     * The JDK reads EC keys on more curves than it computes with. A key that cannot sign is of no
     * use to a TLS client, so the curve is found out here, where the message can say it.
     */
    private fun signs(key: PrivateKey): Boolean =
        try {
            Signature.getInstance("SHA256withECDSA").run {
                initSign(key)
                update(PROBE)
                sign()
            }
            true
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: ProviderException) {
            false
        }
}
