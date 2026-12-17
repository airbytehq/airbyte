/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.security.material.certs.KeyAlgorithm
import io.airbyte.cdk.security.material.certs.KeyFormat
import io.airbyte.cdk.security.material.certs.TestCertificateAuthority
import io.airbyte.cdk.security.material.certs.TestIdentity
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.interfaces.DSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.stream.Stream
import org.bouncycastle.openssl.PKCS8Generator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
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

    @Test
    fun `reads an unencrypted key whose line breaks became spaces`() {
        for (identity in IDENTITIES.values) {
            val pem = identity.keyPem().trim().replace("\n", " ")
            val key = PemPrivateKeys.parse(pem, KEY_SETTING)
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
        private const val UNSUPPORTED_ALGORITHM =
            "Client key: this kind of private key is not supported. Use an RSA key, an EC key " +
                "on the curve P-256, P-384 or P-521, an Ed25519 key or a DSA key."
        private val ENCRYPTED_FORMATS = setOf(KeyFormat.PKCS8_ENCRYPTED, KeyFormat.LEGACY_ENCRYPTED)

        private val AUTHORITY = TestCertificateAuthority()
        private val IDENTITIES: Map<KeyAlgorithm, TestIdentity> =
            KeyAlgorithm.entries.associateWith { AUTHORITY.client("client-$it", it) }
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
