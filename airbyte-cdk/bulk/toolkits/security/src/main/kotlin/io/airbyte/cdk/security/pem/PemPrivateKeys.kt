/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException
import java.io.StringReader
import java.nio.CharBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Provider
import java.security.ProviderException
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo

/**
 * Reads a private key from pasted PEM content.
 *
 * Rules a caller must know:
 * - The first private key block of the content is read. Other blocks, such as a certificate or EC
 *   parameters, and text around the blocks are skipped.
 * - The passphrase only decrypts the pasted key. A key that is not encrypted is read whether or not
 *   a passphrase is given.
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
     * @throws ConfigErrorException when there is no key, the key cannot be read, its format or
     *   algorithm is not supported, or the passphrase is missing or does not open it.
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
                    decrypt(setting, passphrase, passphraseSetting) {
                        val decryptor =
                            JcePEMDecryptorProviderBuilder().setProvider(bouncyCastle).build(it)
                        parsed.decryptKeyPair(decryptor).privateKeyInfo
                    }
                is PKCS8EncryptedPrivateKeyInfo ->
                    decrypt(setting, passphrase, passphraseSetting) {
                        val decryptor =
                            JceOpenSSLPKCS8DecryptorProviderBuilder()
                                .setProvider(bouncyCastle)
                                .build(it)
                        parsed.decryptPrivateKeyInfo(decryptor)
                    }
                else -> throw PemErrors.unreadablePrivateKey(setting)
            }
        return toPrivateKey(withCurve(info, blocks.take(position)), setting)
    }

    /** The object that BouncyCastle reads from [block], or null. The exception is dropped. */
    private fun read(block: PemBlock): Any? =
        try {
            PEMParser(StringReader(block.normalized())).use { it.readObject() }
        } catch (_: Exception) {
            null
        }

    /**
     * Runs [attempt] with the passphrase. A passphrase with characters outside ASCII is tried in
     * the two ways that tools turn it into bytes: as it is, and as its UTF-8 bytes.
     */
    private fun decrypt(
        setting: String,
        passphrase: CharArray?,
        passphraseSetting: String?,
        attempt: (CharArray) -> PrivateKeyInfo,
    ): PrivateKeyInfo {
        if (passphrase == null || passphrase.isEmpty()) {
            throw PemErrors.encryptedKey(setting, passphraseSetting)
        }
        val candidates = mutableListOf(passphrase.copyOf())
        if (passphrase.any { it.code >= ASCII_LIMIT }) candidates += utf8BytesAsChars(passphrase)
        try {
            for (candidate in candidates) {
                try {
                    return attempt(candidate)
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
     * This puts the curve of that block into the key.
     */
    private fun withCurve(info: PrivateKeyInfo, blocksBefore: List<PemBlock>): PrivateKeyInfo {
        val algorithm = info.privateKeyAlgorithm
        if (algorithm.algorithm != X9ObjectIdentifiers.id_ecPublicKey) return info
        if (algorithm.parameters != null) return info
        val parameters = blocksBefore.lastOrNull { it.label == EC_PARAMETERS }?.decode()
        return try {
            val curve = ASN1Primitive.fromByteArray(parameters ?: return info)
            PrivateKeyInfo(
                AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, curve),
                info.parsePrivateKey(),
            )
        } catch (_: Exception) {
            info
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
