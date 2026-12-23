/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshTestFixture.ECDSA
import io.airbyte.cdk.ssh.SshTestFixture.ED25519
import io.airbyte.cdk.ssh.SshTestFixture.PASSPHRASE
import io.airbyte.cdk.ssh.SshTestFixture.PrivateKeys
import io.airbyte.cdk.ssh.SshTestFixture.RSA
import java.security.KeyPair
import java.security.Security
import org.apache.sshd.common.config.keys.KeyUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** [SshPrivateKeyLoader]: every key format, with and without a passphrase. */
class SshPrivateKeyLoaderTest {
    companion object {
        const val WRONG_PASSPHRASE = "not-the-passphrase"

        @JvmStatic
        @BeforeAll
        fun registerBouncyCastle() {
            // As createClient does before the key is read.
            Security.addProvider(BouncyCastleProvider())
        }
    }

    private class KeyFile(
        val format: String,
        val keyType: String,
        val write: (KeyPair, String?) -> String,
        val expectedHeader: String,
        val expectedEncryptedHeader: String = expectedHeader,
    ) {
        val keyPair: KeyPair
            get() = SshTestFixture.key("user-$format", keyType)

        override fun toString() = "$format $keyType"
    }

    private val keyFiles: List<KeyFile> =
        listOf(ED25519, RSA, ECDSA).map {
            KeyFile("OpenSSH", it, PrivateKeys::openSsh, "-----BEGIN OPENSSH PRIVATE KEY-----")
        } +
            listOf(
                KeyFile("PEM", RSA, PrivateKeys::legacyPem, "-----BEGIN RSA PRIVATE KEY-----"),
                KeyFile("PEM", ECDSA, PrivateKeys::legacyPem, "-----BEGIN EC PRIVATE KEY-----"),
            ) +
            listOf(ED25519, RSA, ECDSA).map {
                KeyFile(
                    "PKCS8",
                    it,
                    PrivateKeys::pkcs8,
                    "-----BEGIN PRIVATE KEY-----",
                    "-----BEGIN ENCRYPTED PRIVATE KEY-----",
                )
            }

    private fun assertLoads(file: KeyFile, content: String, passphrase: String?) {
        val loaded: KeyPair = SshPrivateKeyLoader.load(content, passphrase)
        assertTrue(KeyUtils.compareKeys(file.keyPair.public, loaded.public), "$file: public key")
        assertEquals(file.keyType, KeyUtils.getKeyType(loaded))
    }

    private fun configError(content: String, passphrase: String?): String {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                SshPrivateKeyLoader.load(content, passphrase)
            }
        // Nothing of the key, of the passphrase or of a library message may be passed on.
        assertNull(error.cause)
        val message: String = error.message!!
        // No Java exception name either: it means nothing to the person who set the key.
        assertFalse(message.contains("Exception"), message)
        content
            .lines()
            .filter { it.length > 20 && !it.startsWith("-----") }
            .forEach { assertFalse(message.contains(it), "the message quotes the key") }
        if (!passphrase.isNullOrEmpty()) {
            assertFalse(message.contains(passphrase), "the message quotes the passphrase")
        }
        return message
    }

    @TestFactory
    fun `a key without a passphrase loads, with and without a passphrase being set`():
        List<DynamicTest> = keyFiles.map { file ->
        dynamicTest(file.toString()) {
            val content: String = file.write(file.keyPair, null)
            assertEquals(file.expectedHeader, content.lines().first())
            assertLoads(file, content, null)
            assertLoads(file, content, "")
            // A passphrase for a key that has none is harmless.
            assertLoads(file, content, PASSPHRASE)
        }
    }

    @TestFactory
    fun `a passphrase-protected key loads with the right passphrase`(): List<DynamicTest> =
        keyFiles.map { file ->
            dynamicTest(file.toString()) {
                val content: String = file.write(file.keyPair, PASSPHRASE)
                assertEquals(file.expectedEncryptedHeader, content.lines().first())
                assertLoads(file, content, PASSPHRASE)
            }
        }

    @TestFactory
    fun `a passphrase-protected key without a passphrase is a config error`(): List<DynamicTest> =
        keyFiles.map { file ->
            dynamicTest(file.toString()) {
                val content: String = file.write(file.keyPair, PASSPHRASE)
                for (missing in listOf(null, "")) {
                    val message: String = configError(content, missing)
                    assertTrue(message.contains("protected by a passphrase"), message)
                    assertTrue(message.contains("SSH Private Key Passphrase"), message)
                }
            }
        }

    @TestFactory
    fun `a passphrase-protected key with a wrong passphrase is a config error`():
        List<DynamicTest> = keyFiles.map { file ->
        dynamicTest(file.toString()) {
            val content: String = file.write(file.keyPair, PASSPHRASE)
            val message: String = configError(content, WRONG_PASSPHRASE)
            assertEquals(
                "SSH Private Key: the private key cannot be decrypted with the given SSH " +
                    "Private Key Passphrase. Check the passphrase.",
                message,
            )
        }
    }

    @TestFactory
    fun `the single-line form with escaped line breaks loads`(): List<DynamicTest> =
        keyFiles.map { file ->
            dynamicTest(file.toString()) {
                for (passphrase in listOf(null, PASSPHRASE)) {
                    val escaped: String =
                        file.write(file.keyPair, passphrase).trim().replace("\n", "\\n")
                    assertFalse(escaped.contains("\n"))
                    assertLoads(file, escaped, passphrase)
                }
            }
        }

    @Test
    fun `content without a private key is a config error`() {
        val publicKey: String = SshTestFixture.publicKeyLine(SshTestFixture.key("user-OpenSSH"))
        for (content in listOf("", "   \n", "not a key at all", publicKey)) {
            val message: String = configError(content, null)
            assertTrue(message.contains("no private key was found"), message)
        }
    }

    @Test
    fun `a damaged key is a config error`() {
        val keyPair: KeyPair = SshTestFixture.key("user-OpenSSH")
        for (write in
            listOf<(KeyPair, String?) -> String>(
                PrivateKeys::openSsh,
                PrivateKeys::pkcs8,
            )) {
            val lines: List<String> = write(keyPair, null).trim().lines()
            // The first half of the base64 body is missing.
            val body: List<String> = lines.subList(1, lines.size - 1)
            val damaged: String =
                (listOf(lines.first()) +
                        body.joinToString("").let { it.substring(it.length / 2) } +
                        lines.last())
                    .joinToString("\n")
            val message: String = configError(damaged, null)
            assertTrue(
                message.startsWith(
                    "SSH Private Key: the private key cannot be read. Paste the whole private key",
                ),
                message,
            )
        }
    }

    @Test
    fun `an EC key with explicit curve parameters is a config error that says how to convert it`() {
        val content: String =
            PrivateKeys.pkcs8EcWithExplicitCurveParameters(SshTestFixture.key("explicit", ECDSA))
        for (passphrase in listOf(null, PASSPHRASE)) {
            val message: String = configError(content, passphrase)
            assertTrue(message.contains("explicit curve parameters"), message)
            assertTrue(message.contains("ssh-keygen -p -f"), message)
        }
    }
}
