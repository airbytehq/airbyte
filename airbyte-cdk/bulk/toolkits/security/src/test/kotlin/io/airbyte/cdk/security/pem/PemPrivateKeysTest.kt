/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import java.io.StringReader
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.interfaces.DSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.stream.Stream
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.misc.MiscObjectIdentifiers
import org.bouncycastle.asn1.misc.ScryptParams
import org.bouncycastle.asn1.pkcs.EncryptionScheme
import org.bouncycastle.asn1.pkcs.KeyDerivationFunc
import org.bouncycastle.asn1.pkcs.PBES2Parameters
import org.bouncycastle.asn1.pkcs.PBKDF2Params
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo
import org.bouncycastle.pkcs.PKCSException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class PemPrivateKeysTest {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("formats")
    fun `reads each format of each algorithm`(algorithm: KeyAlgorithm, format: KeyFormat) {
        val identity = IDENTITIES.getValue(algorithm)
        val encrypted = format in ENCRYPTED_FORMATS
        val pem = identity.keyPem(format, PASSPHRASE.takeIf { encrypted })
        assertEquals(encrypted, "ENCRYPTED" in pem, "the fixture must build what its name says")

        val key =
            PemPrivateKeys.parse(
                pem,
                KEY_SETTING,
                PASSPHRASE.toCharArray().takeIf { encrypted },
                PASSPHRASE_SETTING,
            )

        assertTrue(PemTestSupport.isPair(key, identity.certificate.publicKey))
        assertEquals(identity.certificate.publicKey.algorithm, key.algorithm)
        // The key is one of the JDK, not one of the library that read the PEM text.
        assertFalse(key.javaClass.name.startsWith("org.bouncycastle"), key.javaClass.name)
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("formats")
    fun `reads each format with other line ends, indentation and text around it`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
    ) {
        val identity = IDENTITIES.getValue(algorithm)
        val encrypted = format in ENCRYPTED_FORMATS
        val pem = identity.keyPem(format, PASSPHRASE.takeIf { encrypted })
        val passphrase = PASSPHRASE.toCharArray().takeIf { encrypted }
        val variants =
            listOf(
                pem.replace("\n", "\r\n"),
                pem.lines().joinToString("\n") { "   \t$it " },
                "Bag Attributes\n    friendlyName = client\n$pem\ntext after the key\n",
                identity.chainPem + pem + identity.certificatePem,
            )
        for (variant in variants) {
            val key = PemPrivateKeys.parse(variant, KEY_SETTING, passphrase, PASSPHRASE_SETTING)
            assertTrue(PemTestSupport.isPair(key, identity.certificate.publicKey))
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("formats")
    fun `reads each format when its line breaks became spaces`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
    ) {
        val identity = IDENTITIES.getValue(algorithm)
        val passphrase = PASSPHRASE.takeIf { format.encrypted }
        val pem = identity.keyPem(format, passphrase)
        for (separator in listOf(" ", "  ", "\t")) {
            val oneLine = pem.trim().replace("\n", separator)
            assertFalse('\n' in oneLine)
            val key = PemPrivateKeys.parse(oneLine, KEY_SETTING, passphrase?.toCharArray())
            assertTrue(PemTestSupport.isPair(key, identity.certificate.publicKey))
        }
    }

    @Test
    fun `reads an EC key after a parameters block`() {
        val pkcs8 = PemTestSupport.der(EC.keyPem())
        val parameters = PemTestSupport.pem("EC PARAMETERS", PemTestSupport.ecParameters(pkcs8))
        val withCurve = PemTestSupport.pem("EC PRIVATE KEY", PemTestSupport.sec1(pkcs8))
        val withoutCurve =
            PemTestSupport.pem("EC PRIVATE KEY", PemTestSupport.sec1(pkcs8, withCurve = false))
        val encrypted =
            PemTestSupport.encryptLegacy(
                "EC PRIVATE KEY",
                PemTestSupport.sec1(pkcs8, withCurve = false),
                PASSPHRASE.toCharArray(),
            )
        for (content in listOf(parameters + withCurve, parameters + withoutCurve)) {
            val key = PemPrivateKeys.parse(content, KEY_SETTING)
            assertTrue(PemTestSupport.isPair(key, EC.certificate.publicKey))
        }
        val key =
            PemPrivateKeys.parse(parameters + encrypted, KEY_SETTING, PASSPHRASE.toCharArray())
        assertTrue(PemTestSupport.isPair(key, EC.certificate.publicKey))

        // Without the parameters block, the key does not say which curve it is on.
        assertConfigError(UNSUPPORTED_ALGORITHM, inputs = listOf(withoutCurve)) {
            PemPrivateKeys.parse(withoutCurve, KEY_SETTING)
        }
    }

    @Test
    fun `a parameters block of another curve is refused`() {
        val p256 = ecPair("secp256r1")
        val p384 = ecPair("secp384r1")
        val parameters256 =
            PemTestSupport.pem("EC PARAMETERS", PemTestSupport.ecParameters(p256.private.encoded))
        val parameters384 =
            PemTestSupport.pem("EC PARAMETERS", PemTestSupport.ecParameters(p384.private.encoded))
        fun key(pair: java.security.KeyPair, bits: Int, withPoint: Boolean): String =
            PemTestSupport.pem(
                "EC PRIVATE KEY",
                PemTestSupport.sec1WithoutCurve(
                    pair.private,
                    pair.public.takeIf { withPoint },
                    bits,
                ),
            )

        // The controls: each key with its own block, with and without the public point.
        for (withPoint in listOf(true, false)) {
            val on256 = PemPrivateKeys.parse(parameters256 + key(p256, 256, withPoint), KEY_SETTING)
            assertTrue(PemTestSupport.isPair(on256, p256.public))
            val on384 = PemPrivateKeys.parse(parameters384 + key(p384, 384, withPoint), KEY_SETTING)
            assertTrue(PemTestSupport.isPair(on384, p384.public))
        }

        val wrong =
            listOf(
                // The public point of the key is not a point of the curve of the block.
                parameters384 + key(p256, 256, withPoint = true),
                parameters256 + key(p384, 384, withPoint = true),
                // Without a public point: the private value is too large for the curve.
                parameters256 + key(p384, 384, withPoint = false),
            )
        for (content in wrong) {
            assertConfigError(
                "Client key: the EC PARAMETERS block does not belong to the private key. " +
                    "Paste the key with the parameters block that was created with it.",
                inputs = listOf(content),
            ) {
                PemPrivateKeys.parse(content, KEY_SETTING)
            }
        }

        // A point of the same curve that belongs to another private value.
        val other256 = ecPair("secp256r1")
        val otherPoint =
            PemTestSupport.pem(
                "EC PRIVATE KEY",
                PemTestSupport.sec1WithoutCurve(p256.private, other256.public, 256),
            )
        assertConfigError(
            "Client key: the EC PARAMETERS block does not belong to the private key. " +
                "Paste the key with the parameters block that was created with it.",
            inputs = listOf(otherPoint),
        ) {
            PemPrivateKeys.parse(parameters256 + otherPoint, KEY_SETTING)
        }
    }

    @Test
    fun `a key without its public point takes a larger curve of the parameters block`() {
        // Nothing in such a key depends on the curve but the size of the private value, so the
        // reader cannot tell that the block is of another key. The key it returns is not the
        // pair of the public key, and ClientIdentity refuses it for that reason.
        val p256 = ecPair("secp256r1")
        val p384 = ecPair("secp384r1")
        val parameters384 =
            PemTestSupport.pem("EC PARAMETERS", PemTestSupport.ecParameters(p384.private.encoded))
        val withoutPoint =
            PemTestSupport.pem(
                "EC PRIVATE KEY",
                PemTestSupport.sec1WithoutCurve(p256.private, null, 256),
            )
        val key = PemPrivateKeys.parse(parameters384 + withoutPoint, KEY_SETTING)
        assertEquals(384, (key as java.security.interfaces.ECPrivateKey).params.order.bitLength())
    }

    @Test
    fun `reads a DSA key in each format`() {
        val pair = KeyPairGenerator.getInstance("DSA").apply { initialize(2048) }.generateKeyPair()
        val pkcs8 = pair.private.encoded
        val traditional = PemTestSupport.traditionalDsa(pkcs8, (pair.public as DSAPublicKey).y)
        val passphrase = PASSPHRASE.toCharArray()
        val contents =
            listOf(
                PemTestSupport.pem("PRIVATE KEY", pkcs8) to null,
                PemTestSupport.pem("DSA PRIVATE KEY", traditional) to null,
                PemTestSupport.encryptPkcs8(pkcs8, passphrase) to passphrase,
                PemTestSupport.encryptLegacy("DSA PRIVATE KEY", traditional, passphrase) to
                    passphrase,
            )
        for ((content, contentPassphrase) in contents) {
            val key = PemPrivateKeys.parse(content, KEY_SETTING, contentPassphrase)
            assertEquals("DSA", key.algorithm)
            assertTrue(PemTestSupport.isPair(key, pair.public))
        }
    }

    @Test
    fun `reads an unencrypted key when a passphrase is given`() {
        val key = PemPrivateKeys.parse(RSA.keyPem(), KEY_SETTING, "unused".toCharArray())
        assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
    }

    @Test
    fun `reads the first key when the content has two`() {
        val key = PemPrivateKeys.parse(EC.keyPem() + RSA.keyPem(), KEY_SETTING)
        assertTrue(PemTestSupport.isPair(key, EC.certificate.publicKey))
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["pässwörd-ключ-鍵", "naïve café", "    ", " two words ", "a", "p@ss;'\"\\&|"],
    )
    fun `reads keys encrypted with unusual passphrases`(passphrase: String) {
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        val pkcs1 = PemTestSupport.pkcs1(pkcs8)
        val asTyped = passphrase.toCharArray()
        // The UTF-8 bytes of the passphrase, which is what OpenSSL derives the key from.
        val utf8 = PemTestSupport.utf8Passphrase(passphrase)
        val contents =
            listOf(
                PemTestSupport.encryptPkcs8(pkcs8, asTyped),
                PemTestSupport.encryptPkcs8(pkcs8, asTyped, PKCS8Generator.PRF_HMACSHA1),
                PemTestSupport.encryptPkcs8(pkcs8, utf8, PKCS8Generator.PRF_HMACSHA1),
                PemTestSupport.encryptPkcs8(
                    pkcs8,
                    asTyped,
                    cipher = PKCS8Generator.PBE_SHA1_3DES,
                ),
                PemTestSupport.encryptLegacy("RSA PRIVATE KEY", pkcs1, asTyped),
                PemTestSupport.encryptLegacy("RSA PRIVATE KEY", pkcs1, utf8),
            )
        for (content in contents) {
            val given = passphrase.toCharArray()
            val key = PemPrivateKeys.parse(content, KEY_SETTING, given, PASSPHRASE_SETTING)
            assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
            assertEquals(passphrase, String(given), "the caller's passphrase must stay as it was")

            assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(passphrase + "x")) {
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    (passphrase + "x").toCharArray(),
                    PASSPHRASE_SETTING,
                )
            }
        }
    }

    @Test
    fun `the UTF-8 bytes of a passphrase are tried only where the first way is not UTF-8`() {
        val passphrase = "pässwörd-ключ-鍵"
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        // One char for each UTF-8 byte: what a tool that takes the bytes of the terminal uses.
        val utf8 = PemTestSupport.utf8Passphrase(passphrase)

        // PBES2 with HMAC-SHA256 reads the passphrase as UTF-8 in the first place. A key that
        // was encrypted with the chars of the UTF-8 bytes has another passphrase.
        val sha256 = PemTestSupport.encryptPkcs8(pkcs8, utf8)
        assertConfigError(WRONG_PASSPHRASE, listOf(sha256), listOf(passphrase)) {
            PemPrivateKeys.parse(sha256, KEY_SETTING, passphrase.toCharArray(), PASSPHRASE_SETTING)
        }
        // The control: that key opens with the passphrase it was encrypted with.
        assertTrue(
            PemTestSupport.isPair(
                PemPrivateKeys.parse(sha256, KEY_SETTING, utf8.copyOf(), PASSPHRASE_SETTING),
                RSA.certificate.publicKey,
            ),
        )

        // The schemes that do not read UTF-8 get the second way.
        val others =
            listOf(
                PemTestSupport.encryptPkcs8(pkcs8, utf8, PKCS8Generator.PRF_HMACSHA1),
                PemTestSupport.encryptPkcs8(pkcs8, utf8, cipher = PKCS8Generator.PBE_SHA1_3DES),
                PemTestSupport.encryptLegacy(
                    "RSA PRIVATE KEY",
                    PemTestSupport.pkcs1(pkcs8),
                    utf8,
                ),
            )
        for (content in others) {
            val key =
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    passphrase.toCharArray(),
                    PASSPHRASE_SETTING,
                )
            assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
        }
    }

    @Test
    fun `a PKCS#12 scheme key that a tool encrypted from the UTF-8 bytes needs the second way`() {
        val passphrase = "pässwörd-ключ-鍵"
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        val content = PemTestSupport.encryptPkcs12SchemeFromUtf8Bytes(pkcs8, passphrase)

        // The library alone reads each character of the passphrase as one unit, and does not
        // open the key with the passphrase as the user types it.
        fun libraryOpens(given: CharArray): Boolean =
            try {
                val encrypted =
                    PEMParser(StringReader(content)).use { it.readObject() }
                        as PKCS8EncryptedPrivateKeyInfo
                encrypted.decryptPrivateKeyInfo(
                    JceOpenSSLPKCS8DecryptorProviderBuilder()
                        .setProvider(PemTestSupport.bouncyCastle)
                        .build(given),
                )
                true
            } catch (_: PKCSException) {
                false
            }
        assertFalse(libraryOpens(passphrase.toCharArray()))
        assertTrue(libraryOpens(PemTestSupport.utf8Passphrase(passphrase)))

        // The reader opens it with the passphrase as the user types it.
        val key =
            PemPrivateKeys.parse(
                content,
                KEY_SETTING,
                passphrase.toCharArray(),
                PASSPHRASE_SETTING,
            )
        assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
        assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(passphrase + "x")) {
            PemPrivateKeys.parse(
                content,
                KEY_SETTING,
                (passphrase + "x").toCharArray(),
                PASSPHRASE_SETTING,
            )
        }
        // A passphrase of ASCII characters is the same in both ways.
        val ascii = PemTestSupport.encryptPkcs12SchemeFromUtf8Bytes(pkcs8, "correct horse")
        assertTrue(
            PemTestSupport.isPair(
                PemPrivateKeys.parse(
                    ascii,
                    KEY_SETTING,
                    "correct horse".toCharArray(),
                    PASSPHRASE_SETTING,
                ),
                RSA.certificate.publicKey,
            ),
        )
    }

    @Test
    fun `a key encrypted with scrypt opens`() {
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        // The passphrase is read as UTF-8 in the first place: one way is tried.
        for (passphrase in listOf(PASSPHRASE, "pässwörd-ключ-鍵")) {
            val content = PemTestSupport.encryptPkcs8Scrypt(pkcs8, passphrase.toCharArray())
            val key =
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    passphrase.toCharArray(),
                    PASSPHRASE_SETTING,
                )
            assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
            assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(passphrase + "x")) {
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    (passphrase + "x").toCharArray(),
                    PASSPHRASE_SETTING,
                )
            }
        }
    }

    /**
     * The content of a key that was encrypted with the default scrypt parameters, with other
     * parameters written into it. A reader that derives a key from them gets another key than the
     * one of the content.
     */
    private fun scryptContent(n: BigInteger, r: BigInteger, p: BigInteger): String {
        val ordinary =
            PemTestSupport.encryptPkcs8Scrypt(
                PemTestSupport.der(RSA.keyPem()),
                PASSPHRASE.toCharArray(),
            )
        return PemTestSupport.withEncryptionAlgorithm(ordinary) { algorithm ->
            val parameters = PBES2Parameters.getInstance(algorithm.parameters)
            val scrypt = ScryptParams.getInstance(parameters.keyDerivationFunc.parameters)
            AlgorithmIdentifier(
                algorithm.algorithm,
                PBES2Parameters(
                    KeyDerivationFunc(
                        MiscObjectIdentifiers.id_scrypt,
                        ScryptParams(scrypt.salt, n, r, p, scrypt.keyLength),
                    ),
                    parameters.encryptionScheme,
                ),
            )
        }
    }

    @ParameterizedTest(name = "N={0} r={1} p={2}")
    @MethodSource("scryptParametersInsideTheLimits")
    fun `scrypt parameters inside the limits are derived`(n: Long, r: Long, p: Long) {
        // Derived, and then the wrong key for the content, which was encrypted with other
        // parameters.
        val content = scryptContent(n.toBigInteger(), r.toBigInteger(), p.toBigInteger())
        assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(PASSPHRASE)) {
            PemPrivateKeys.parse(content, KEY_SETTING, PASSPHRASE.toCharArray(), PASSPHRASE_SETTING)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scryptParametersOutsideTheLimits")
    fun `scrypt parameters outside the limits are refused before the derivation runs`(
        case: String,
        n: BigInteger,
        r: BigInteger,
        p: BigInteger,
    ) {
        assertFalse(PemPrivateKeys.withinScryptLimits(n, r, p), case)
        val content = scryptContent(n, r, p)
        // A derivation with these parameters takes memory or time that the test does not have:
        // the time limit fails the test when one starts.
        assertTimeoutPreemptively(REFUSAL_TIME_LIMIT) {
            assertConfigError(UNSUPPORTED_ENCRYPTION, listOf(content), listOf(PASSPHRASE)) {
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    PASSPHRASE.toCharArray(),
                    PASSPHRASE_SETTING,
                )
            }
        }
    }

    @Test
    fun `the scrypt limits count the three parameters`() {
        fun within(n: Long, r: Long, p: Long): Boolean =
            PemPrivateKeys.withinScryptLimits(n.toBigInteger(), r.toBigInteger(), p.toBigInteger())
        val memory: Long = PemPrivateKeys.MAXIMUM_SCRYPT_MEMORY
        val work: Long = PemPrivateKeys.MAXIMUM_SCRYPT_WORK
        assertEquals(64L * 1024 * 1024, memory)
        assertEquals(1L shl 22, work)

        // The parameters that OpenSSL writes by default: 16 MiB, and 1/32 of the work limit.
        assertTrue(within(SCRYPT_COST, SCRYPT_BLOCK_SIZE, 1))
        assertEquals(work, 32 * SCRYPT_COST * SCRYPT_BLOCK_SIZE)

        // Memory is 128 × r × (N + p): exactly the limit, and one block more.
        assertEquals(memory, 128 * 2 * (262_142L + 2))
        assertTrue(within(262_142, 2, 2))
        assertFalse(within(262_143, 2, 2))
        assertFalse(within(262_142, 2, 3))
        // A mixing buffer of 64 MiB leaves no room for the blocks that are mixed.
        assertFalse(within(65_536, 8, 1))
        // The parallelization parameter alone takes memory too.
        assertTrue(within(2, 8, 65_534))
        assertFalse(within(2, 8, 65_535))

        // Work is N × r × p: exactly the limit, and above it with little memory.
        assertTrue(within(SCRYPT_COST, SCRYPT_BLOCK_SIZE, 32))
        assertFalse(within(SCRYPT_COST, SCRYPT_BLOCK_SIZE, 33))
        assertTrue(within(1024, 1, 4096))
        assertFalse(within(1024, 1, 4097))

        // Values that are missing, not positive, or too large for the arithmetic.
        val one = BigInteger.ONE
        assertFalse(PemPrivateKeys.withinScryptLimits(null, one, one))
        assertFalse(PemPrivateKeys.withinScryptLimits(one, null, one))
        assertFalse(PemPrivateKeys.withinScryptLimits(one, one, null))
        for (value in listOf(BigInteger.ZERO, one.negate(), one.shiftLeft(31), one.shiftLeft(64))) {
            assertFalse(PemPrivateKeys.withinScryptLimits(value, one, one), "N=$value")
            assertFalse(PemPrivateKeys.withinScryptLimits(one, value, one), "r=$value")
            assertFalse(PemPrivateKeys.withinScryptLimits(one, one, value), "p=$value")
        }
        val largestInt = BigInteger.valueOf(Int.MAX_VALUE.toLong())
        assertFalse(PemPrivateKeys.withinScryptLimits(largestInt, largestInt, largestInt))
    }

    /** The kinds of key encryption that carry an iteration count. */
    enum class IterationScheme {
        PBKDF2_HMAC_SHA256,
        PBKDF2_HMAC_SHA1,
        PKCS12_SHA1_3DES,
    }

    /**
     * The content of a key that was encrypted with the iteration count that the library writes,
     * with another count written into it. A reader that derives a key from that count gets another
     * key than the one of the content.
     */
    private fun iterationContent(scheme: IterationScheme, iterations: BigInteger): String {
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        val passphrase = PASSPHRASE.toCharArray()
        // Both parameter structures are a sequence of the salt, the iteration count and the rest.
        fun withCount(parameters: ASN1Encodable): ASN1Sequence {
            val fields: Array<ASN1Encodable> = ASN1Sequence.getInstance(parameters).toArray()
            fields[1] = ASN1Integer(iterations)
            return DERSequence(fields)
        }
        fun pbkdf2(function: AlgorithmIdentifier): String =
            PemTestSupport.withEncryptionAlgorithm(
                PemTestSupport.encryptPkcs8(pkcs8, passphrase, function),
            ) { algorithm ->
                val parameters = PBES2Parameters.getInstance(algorithm.parameters)
                AlgorithmIdentifier(
                    algorithm.algorithm,
                    PBES2Parameters(
                        KeyDerivationFunc(
                            PKCSObjectIdentifiers.id_PBKDF2,
                            withCount(parameters.keyDerivationFunc.parameters),
                        ),
                        parameters.encryptionScheme,
                    ),
                )
            }
        return when (scheme) {
            IterationScheme.PBKDF2_HMAC_SHA256 -> pbkdf2(PKCS8Generator.PRF_HMACSHA256)
            IterationScheme.PBKDF2_HMAC_SHA1 -> pbkdf2(PKCS8Generator.PRF_HMACSHA1)
            IterationScheme.PKCS12_SHA1_3DES ->
                PemTestSupport.withEncryptionAlgorithm(
                    PemTestSupport.encryptPkcs8(
                        pkcs8,
                        passphrase,
                        cipher = PKCS8Generator.PBE_SHA1_3DES,
                    ),
                ) {
                    AlgorithmIdentifier(it.algorithm, withCount(it.parameters))
                }
        }
    }

    /**
     * The reader has no limit of its own for the iteration count: BouncyCastle refuses a count
     * above 10,000,000 (`org.bouncycastle.pbe.max_iteration_count`), and the reader reports that as
     * an encryption that it does not have. This test fails when a version of the library derives a
     * key from such a count; the reader then needs a limit of its own.
     */
    @ParameterizedTest(name = "{0}, {1} iterations")
    @MethodSource("iterationCountsThatAreRefused")
    fun `an iteration count above ten million is refused before the derivation runs`(
        scheme: IterationScheme,
        iterations: BigInteger,
    ) {
        val content = iterationContent(scheme, iterations)
        // A derivation with such a count takes minutes: the time limit fails the test when one
        // starts.
        assertTimeoutPreemptively(REFUSAL_TIME_LIMIT) {
            assertConfigError(UNSUPPORTED_ENCRYPTION, listOf(content), listOf(PASSPHRASE)) {
                PemPrivateKeys.parse(
                    content,
                    KEY_SETTING,
                    PASSPHRASE.toCharArray(),
                    PASSPHRASE_SETTING,
                )
            }
        }
    }

    @ParameterizedTest
    @EnumSource(IterationScheme::class)
    fun `an iteration count far above what the tools write is derived`(scheme: IterationScheme) {
        // Derived, and then the wrong key for the content, which was encrypted with another count.
        val content = iterationContent(scheme, BigInteger.valueOf(1_000_000))
        assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(PASSPHRASE)) {
            PemPrivateKeys.parse(content, KEY_SETTING, PASSPHRASE.toCharArray(), PASSPHRASE_SETTING)
        }
    }

    /** The largest count that is derived. It takes some seconds. */
    @Test
    fun `ten million iterations are derived`() {
        val content =
            iterationContent(IterationScheme.PBKDF2_HMAC_SHA256, BigInteger.valueOf(10_000_000))
        assertConfigError(WRONG_PASSPHRASE, listOf(content), listOf(PASSPHRASE)) {
            PemPrivateKeys.parse(content, KEY_SETTING, PASSPHRASE.toCharArray(), PASSPHRASE_SETTING)
        }
    }

    @Test
    fun `an encryption that the reader does not have is not a wrong passphrase`() {
        val pkcs8 = PemTestSupport.der(RSA.keyPem())
        val encrypted = PemTestSupport.encryptPkcs8(pkcs8, PASSPHRASE.toCharArray())
        val unknown = ASN1ObjectIdentifier("1.2.3.4.5")
        fun pbes2(change: (PBES2Parameters, PBKDF2Params) -> PBES2Parameters): String =
            PemTestSupport.withEncryptionAlgorithm(encrypted) { algorithm ->
                val parameters = PBES2Parameters.getInstance(algorithm.parameters)
                val derivation = PBKDF2Params.getInstance(parameters.keyDerivationFunc.parameters)
                AlgorithmIdentifier(algorithm.algorithm, change(parameters, derivation))
            }
        val legacy =
            PemTestSupport.encryptLegacy(
                "RSA PRIVATE KEY",
                PemTestSupport.pkcs1(pkcs8),
                PASSPHRASE.toCharArray(),
            )
        val contents =
            mapOf(
                "a scheme without a name" to
                    PemTestSupport.withEncryptionAlgorithm(encrypted) {
                        AlgorithmIdentifier(unknown, it.parameters)
                    },
                "a cipher without a name" to
                    pbes2 { parameters, _ ->
                        PBES2Parameters(
                            parameters.keyDerivationFunc,
                            EncryptionScheme(unknown, parameters.encryptionScheme.parameters),
                        )
                    },
                "a key derivation without a name" to
                    pbes2 { parameters, derivation ->
                        PBES2Parameters(
                            KeyDerivationFunc(unknown, derivation),
                            parameters.encryptionScheme,
                        )
                    },
                "a function of the key derivation without a name" to
                    pbes2 { parameters, derivation ->
                        PBES2Parameters(
                            KeyDerivationFunc(
                                PKCSObjectIdentifiers.id_PBKDF2,
                                PBKDF2Params(
                                    derivation.salt,
                                    derivation.iterationCount.toInt(),
                                    AlgorithmIdentifier(unknown, DERNull.INSTANCE),
                                ),
                            ),
                            parameters.encryptionScheme,
                        )
                    },
                "a cipher name of OpenSSL that the reader does not have" to
                    legacy.replace("DEK-Info: AES-256-CBC", "DEK-Info: CAMELLIA-256-CBC"),
                "a key size that the cipher does not have" to
                    legacy.replace("DEK-Info: AES-256-CBC", "DEK-Info: AES-512-CBC"),
            )
        for ((what, content) in contents) {
            // The message is the same with the right passphrase and with a wrong one.
            for (passphrase in listOf(PASSPHRASE, "not-the-passphrase")) {
                val error =
                    assertConfigError(
                        "Client key: the private key is encrypted with a cipher or a key " +
                            "derivation that is not supported. Use a key in PKCS#8 format that " +
                            "is encrypted with AES-256, or a key that is not encrypted.",
                        listOf(content),
                        listOf(passphrase),
                    ) {
                        PemPrivateKeys.parse(
                            content,
                            KEY_SETTING,
                            passphrase.toCharArray(),
                            PASSPHRASE_SETTING,
                        )
                    }
                assertTrue(error.message!!.isNotEmpty(), what)
            }
        }
        // The control: the keys that the changed ones were made from open.
        for (content in listOf(encrypted, legacy)) {
            val key = PemPrivateKeys.parse(content, KEY_SETTING, PASSPHRASE.toCharArray())
            assertTrue(PemTestSupport.isPair(key, RSA.certificate.publicKey))
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("encryptedFormats")
    fun `a wrong passphrase is an error of the passphrase setting`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
    ) {
        val pem = IDENTITIES.getValue(algorithm).keyPem(format, PASSPHRASE)
        val wrong = "not-the-passphrase"
        assertConfigError(WRONG_PASSPHRASE, listOf(pem), listOf(wrong, PASSPHRASE)) {
            PemPrivateKeys.parse(pem, KEY_SETTING, wrong.toCharArray(), PASSPHRASE_SETTING)
        }
        // Without a passphrase setting, the message names the key setting.
        assertConfigError(
            "Client key: the passphrase does not open the private key.",
            listOf(pem),
            listOf(wrong, PASSPHRASE),
        ) {
            PemPrivateKeys.parse(pem, KEY_SETTING, wrong.toCharArray())
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("encryptedFormats")
    fun `an encrypted key without a passphrase is an error`(
        algorithm: KeyAlgorithm,
        format: KeyFormat,
    ) {
        val pem = IDENTITIES.getValue(algorithm).keyPem(format, PASSPHRASE)
        for (passphrase in listOf(null, CharArray(0))) {
            assertConfigError(
                "Client key: the private key is encrypted. " +
                    "Enter its passphrase in Client key password.",
                listOf(pem),
                listOf(PASSPHRASE),
            ) {
                PemPrivateKeys.parse(pem, KEY_SETTING, passphrase, PASSPHRASE_SETTING)
            }
            assertConfigError(
                "Client key: the private key is encrypted. " +
                    "Paste a private key that is not encrypted.",
                listOf(pem),
                listOf(PASSPHRASE),
            ) {
                PemPrivateKeys.parse(pem, KEY_SETTING, passphrase)
            }
        }
    }

    @Test
    fun `an OpenSSH-format key is refused with a message that names the format`() {
        val openSsh =
            PemTestSupport.pem(
                "OPENSSH PRIVATE KEY",
                "openssh-key-v1\u0000 with content that must stay private".toByteArray(),
            )
        assertConfigError(
            "Client key: the OpenSSH private key format is not supported. " +
                "Use a PEM key in PKCS#8, PKCS#1 or SEC1 format.",
            listOf(openSsh),
        ) {
            PemPrivateKeys.parse(openSsh, KEY_SETTING, PASSPHRASE.toCharArray(), PASSPHRASE_SETTING)
        }
    }

    @Test
    fun `a key block of another kind is refused`() {
        val content = PemTestSupport.pem("SSH2 ENCRYPTED PRIVATE KEY", ByteArray(96) { 7 })
        assertConfigError(
            "Client key: this private key format is not supported. " +
                "Use a PEM key in PKCS#8, PKCS#1 or SEC1 format.",
            listOf(content),
        ) {
            PemPrivateKeys.parse(content, KEY_SETTING)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "",
                "  \n",
                "not-a-key-and-it-must-stay-private",
                "PuTTY-User-Key-File-3: ssh-ed25519\nEncryption: none\nPrivate-Lines: 1",
                "-----BEGIN PUBLIC KEY-----\nbm90LWEta2V5LW5vdC1hLWtleQ==\n-----END PUBLIC KEY-----",
                "-----END PRIVATE KEY-----",
            ],
    )
    fun `content without a private key block has no private key`(content: String) {
        val inputs = listOf(content).filter { PemTestSupport.bodyLines(it).isNotEmpty() }
        assertConfigError("Client key: no private key found. Paste a PEM private key.", inputs) {
            PemPrivateKeys.parse(content, KEY_SETTING)
        }
    }

    @Test
    fun `a certificate in the key setting has no private key`() {
        assertConfigError(
            "Client key: no private key found. Paste a PEM private key.",
            listOf(RSA.certificatePem),
        ) {
            PemPrivateKeys.parse(RSA.certificatePem, KEY_SETTING)
        }
    }

    @Test
    fun `a key that is cut or damaged cannot be read`() {
        val pem = RSA.keyPem()
        val pkcs1 = RSA.keyPem(KeyFormat.PKCS1)
        val contents =
            listOf(
                pem.substringBefore("-----END"),
                pem.lines().filterIndexed { index, _ -> index != 4 }.joinToString("\n"),
                pkcs1.lines().filterIndexed { index, _ -> index != 4 }.joinToString("\n"),
                PemTestSupport.pem("PRIVATE KEY", "not-a-key-not-a-key-not-a-key".toByteArray()),
                PemTestSupport.pem("ENCRYPTED PRIVATE KEY", PemTestSupport.der(pem)),
                "-----BEGIN PRIVATE KEY-----\n!!not*base64!!\n-----END PRIVATE KEY-----\n",
                "-----BEGIN PRIVATE KEY-----\n-----END PRIVATE KEY-----\n",
            )
        for (content in contents) {
            val inputs = listOf(content).filter { PemTestSupport.bodyLines(it).isNotEmpty() }
            assertConfigError(
                "Client key: the private key cannot be read. " +
                    "Paste the complete key, with its first and last line.",
                inputs,
            ) {
                PemPrivateKeys.parse(content, KEY_SETTING, PASSPHRASE.toCharArray())
            }
        }
    }

    @Test
    fun `a key of another algorithm or curve is refused`() {
        val ed448 = KeyPairGenerator.getInstance("Ed448").generateKeyPair().private
        val otherCurve =
            KeyPairGenerator.getInstance("EC", PemTestSupport.bouncyCastle)
                .apply { initialize(ECGenParameterSpec("secp256k1")) }
                .generateKeyPair()
                .private
        for (key in listOf(ed448, otherCurve)) {
            val content = PemTestSupport.pem("PRIVATE KEY", key.encoded)
            assertConfigError(UNSUPPORTED_ALGORITHM, listOf(content)) {
                PemPrivateKeys.parse(content, KEY_SETTING)
            }
        }
    }

    @Test
    fun `reading keys registers no security provider`() {
        val before = Security.getProviders().map { it.name }
        for (identity in IDENTITIES.values) {
            val key: PrivateKey =
                PemPrivateKeys.parse(
                    identity.keyPem(KeyFormat.PKCS8_ENCRYPTED, PASSPHRASE),
                    KEY_SETTING,
                    PASSPHRASE.toCharArray(),
                )
            assertTrue(PemTestSupport.isPair(key, identity.certificate.publicKey))
        }
        assertEquals(before, Security.getProviders().map { it.name })
        assertEquals(null, Security.getProvider("BC"))
    }

    companion object {
        private const val KEY_SETTING = "Client key"
        private const val PASSPHRASE_SETTING = "Client key password"
        private const val PASSPHRASE = "correct horse battery staple"
        private const val WRONG_PASSPHRASE =
            "Client key password: the passphrase does not open the private key."
        private const val UNSUPPORTED_ENCRYPTION =
            "Client key: the private key is encrypted with a cipher or a key derivation that " +
                "is not supported. Use a key in PKCS#8 format that is encrypted with AES-256, " +
                "or a key that is not encrypted."
        private const val SCRYPT_COST: Long = PemTestSupport.SCRYPT_COST.toLong()
        private const val SCRYPT_BLOCK_SIZE: Long = PemTestSupport.SCRYPT_BLOCK_SIZE.toLong()

        /** Loose: a refusal takes milliseconds, and a derivation that is refused takes minutes. */
        private val REFUSAL_TIME_LIMIT: Duration = Duration.ofSeconds(20)

        @JvmStatic
        fun scryptParametersInsideTheLimits(): Stream<Arguments> =
            Stream.of(
                // Twice the memory of the default parameters.
                Arguments.of(2 * SCRYPT_COST, SCRYPT_BLOCK_SIZE, 1L),
                // The work limit, with the memory of the default parameters.
                Arguments.of(SCRYPT_COST, SCRYPT_BLOCK_SIZE, 32L),
            )

        @JvmStatic
        fun iterationCountsThatAreRefused(): Stream<Arguments> {
            val one = BigInteger.ONE
            val counts: List<BigInteger> =
                listOf(
                    BigInteger.valueOf(10_000_001),
                    BigInteger.valueOf(Int.MAX_VALUE.toLong()),
                    one.shiftLeft(31),
                    // 2048 as an Int.
                    one.shiftLeft(32).add(BigInteger.valueOf(2048)),
                    one.shiftLeft(64),
                )
            return IterationScheme.entries
                .flatMap { scheme -> counts.map { Arguments.of(scheme, it) } }
                .stream()
        }

        @JvmStatic
        fun scryptParametersOutsideTheLimits(): Stream<Arguments> {
            fun big(value: Long): BigInteger = value.toBigInteger()
            fun case(name: String, n: BigInteger, r: BigInteger, p: BigInteger): Arguments =
                Arguments.of(name, n, r, p)
            val one = BigInteger.ONE
            val cost = big(SCRYPT_COST)
            val blockSize = big(SCRYPT_BLOCK_SIZE)
            val largestInt = big(Int.MAX_VALUE.toLong())
            return Stream.of(
                case("large N: a mixing buffer of 64 MiB", big(65_536), blockSize, one),
                case("large N: 128 MiB", big(131_072), blockSize, one),
                case("large N: 1 GiB", big(1_048_576), blockSize, one),
                case("small N, huge p: 128 MiB of blocks", big(2), blockSize, big(131_072)),
                case("small N, huge p: the largest p of r = 8", big(2), blockSize, big(262_143)),
                case("small N, huge p: the largest p of r = 1", big(2), one, big(2_097_151)),
                case("memory inside the limit, work one step above it", cost, blockSize, big(33)),
                case(
                    "memory inside the limit, work of minutes",
                    big(32_768),
                    blockSize,
                    big(32_767),
                ),
                case("N that is 16384 as an Int", one.shiftLeft(32).add(cost), blockSize, one),
                case("r that is 8 as an Int", cost, one.shiftLeft(32).add(blockSize), one),
                case("p that is 1 as an Int", cost, blockSize, one.shiftLeft(32).add(one)),
                case("N of 2^63", one.shiftLeft(63), blockSize, one),
                case("three values of 2^31 - 1", largestInt, largestInt, largestInt),
                case("N of zero", BigInteger.ZERO, blockSize, one),
                case("p of zero", cost, blockSize, BigInteger.ZERO),
                case("a negative r", cost, blockSize.negate(), one),
            )
        }

        private const val UNSUPPORTED_ALGORITHM =
            "Client key: this kind of private key is not supported. Use an RSA key, an EC key " +
                "on the curve P-256, P-384 or P-521, an Ed25519 key or a DSA key."
        private val ENCRYPTED_FORMATS = setOf(KeyFormat.PKCS8_ENCRYPTED, KeyFormat.LEGACY_ENCRYPTED)

        private val AUTHORITY = TestCertificateAuthority()
        private val IDENTITIES: Map<KeyAlgorithm, TestIdentity> =
            KeyAlgorithm.entries.associateWith { AUTHORITY.client("client-$it", it) }

        private fun ecPair(curve: String): java.security.KeyPair =
            KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec(curve)) }
                .generateKeyPair()

        private val RSA = IDENTITIES.getValue(KeyAlgorithm.RSA_2048)
        private val EC = IDENTITIES.getValue(KeyAlgorithm.EC_P256)

        /** The formats that exist for each algorithm. */
        private val FORMATS: List<Pair<KeyAlgorithm, KeyFormat>> =
            listOf(
                KeyAlgorithm.RSA_2048 to KeyFormat.PKCS8,
                KeyAlgorithm.RSA_2048 to KeyFormat.PKCS1,
                KeyAlgorithm.RSA_2048 to KeyFormat.PKCS8_ENCRYPTED,
                KeyAlgorithm.RSA_2048 to KeyFormat.LEGACY_ENCRYPTED,
                KeyAlgorithm.EC_P256 to KeyFormat.PKCS8,
                KeyAlgorithm.EC_P256 to KeyFormat.SEC1,
                KeyAlgorithm.EC_P256 to KeyFormat.PKCS8_ENCRYPTED,
                KeyAlgorithm.EC_P256 to KeyFormat.LEGACY_ENCRYPTED,
                KeyAlgorithm.ED25519 to KeyFormat.PKCS8,
                KeyAlgorithm.ED25519 to KeyFormat.PKCS8_ENCRYPTED,
            )

        @JvmStatic
        fun formats(): Stream<Arguments> =
            FORMATS.stream().map { Arguments.of(it.first, it.second) }

        @JvmStatic
        fun encryptedFormats(): Stream<Arguments> =
            FORMATS.filter { it.second in ENCRYPTED_FORMATS }
                .stream()
                .map { Arguments.of(it.first, it.second) }
    }
}
