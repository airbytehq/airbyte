/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshTestFixture.ECDSA
import io.airbyte.cdk.ssh.SshTestFixture.ED25519
import io.airbyte.cdk.ssh.SshTestFixture.RSA
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.publicKeyLine
import io.airbyte.cdk.ssh.SshTrustedKeyParser.Setting
import java.security.PublicKey
import java.util.Base64
import org.apache.sshd.common.config.keys.KeyUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [SshTrustedKeyParser] and [SshTrustedHostMaterial]: what a pasted setting may contain. */
class SshTrustedKeyParserTest {
    private val ed25519: String = publicKeyLine(key("host", ED25519))
    private val rsa: String = publicKeyLine(key("host", RSA))
    private val ecdsa: String = publicKeyLine(key("host", ECDSA))
    private val ca: String = publicKeyLine(key("ca", ED25519))

    private fun assertKeys(expected: List<PublicKey>, actual: List<PublicKey>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (e, a) -> assertTrue(KeyUtils.compareKeys(e, a)) }
    }

    private fun refused(content: String, setting: Setting = Setting.HOST_KEYS): String {
        val error =
            assertThrows(
                ConfigErrorException::class.java,
                {
                    SshTrustedKeyParser.parse(content, setting)
                },
            ) {
                "accepted: $content"
            }
        assertNull(error.cause)
        return error.message!!
    }

    @Test
    fun `a bare public key is accepted, with and without a comment`() {
        for (content in
            listOf(ed25519, "$ed25519 root@bastion", "  $ed25519  \n", "$ed25519 a b c\r\n")) {
            assertKeys(
                listOf(key("host", ED25519).public),
                SshTrustedKeyParser.parse(content, Setting.HOST_KEYS),
            )
        }
    }

    @Test
    fun `every supported key type is accepted`() {
        val p384 = KeyUtils.generateKeyPair("ecdsa-sha2-nistp384", 384).public
        val p521 = KeyUtils.generateKeyPair("ecdsa-sha2-nistp521", 521).public
        val keys: List<PublicKey> =
            listOf(key("host", ED25519), key("host", RSA), key("host", ECDSA)).map { it.public } +
                listOf(p384, p521)
        val parsed: List<PublicKey> =
            SshTrustedKeyParser.parse(
                keys.joinToString("\n") { publicKeyLine(it) },
                Setting.HOST_KEYS,
            )
        assertKeys(keys, parsed)
        assertEquals(
            SshTrustedKeyParser.SUPPORTED_KEY_TYPES.toSet(),
            parsed.map { KeyUtils.getKeyType(it) }.toSet(),
        )
    }

    @Test
    fun `ssh-keyscan output is accepted as it is and the host field is ignored`() {
        val content =
            """
            # bastion.example.com:22 SSH-2.0-OpenSSH_9.6
            bastion.example.com $rsa
            # bastion.example.com:22 SSH-2.0-OpenSSH_9.6
            bastion.example.com,10.0.0.7 $ecdsa
            [bastion.example.com]:2222 $ed25519 with a comment

            ${SshTestFixture.hashedHost("bastion.example.com")} $ed25519
            """
                .trimIndent()
        assertTrue(content.lines().any { it.startsWith("|1|") })
        val material: SshTrustedHostMaterial = SshTrustedHostMaterial.parse(content, null)
        assertKeys(
            listOf(key("host", RSA), key("host", ECDSA), key("host", ED25519), key("host", ED25519))
                .map { it.public },
            material.hostKeys,
        )
        assertTrue(material.caKeys.isEmpty())
        assertFalse(material.isEmpty)
    }

    @Test
    fun `null or blank content is not configured`() {
        for (content in listOf(null, "", "   ", "\n\n", " \n\t\n")) {
            assertTrue(SshTrustedKeyParser.parse(content, Setting.HOST_KEYS).isEmpty())
            assertTrue(SshTrustedKeyParser.parse(content, Setting.HOST_CA_KEYS).isEmpty())
            assertTrue(SshTrustedHostMaterial.parse(content, content).isEmpty)
        }
    }

    @Test
    fun `content with comment lines only is refused, not taken as not configured`() {
        for (content in listOf("# only a comment", " \n# a\n\t\n# b\n")) {
            for (setting in Setting.entries) {
                val e: ConfigErrorException =
                    assertThrows(ConfigErrorException::class.java) {
                        SshTrustedKeyParser.parse(content, setting)
                    }
                assertTrue(e.message!!.startsWith(setting.displayName), e.message)
                assertTrue(e.message!!.contains("no public key was found"), e.message)
            }
        }
    }

    @Test
    fun `a line that is not a public key is refused with its line number and without its text`() {
        val cases: List<Pair<String, Int>> =
            listOf(
                "not a key at all" to 1,
                "ssh-ed25519" to 1,
                "bastion.example.com ssh-ed25519" to 1,
                "$ed25519\nsecond line is garbage" to 2,
                "# comment\n\n$ed25519\n$rsa\nbastion.example.com" to 5,
                "bastion.example.com 10.0.0.7 $ed25519" to 1,
                "ssh-ed25519 !!!!not-base64!!!!" to 1,
                // Truncated, as when half a line was copied.
                ed25519.dropLast(8) to 1,
                // The key type does not belong to the key.
                "ssh-rsa ${ed25519.split(" ")[1]}" to 1,
                "ecdsa-sha2-nistp384 ${ecdsa.split(" ")[1]}" to 1,
                // Trailing bytes after the key.
                "ssh-ed25519 " +
                    Base64.getEncoder()
                        .encodeToString(
                            Base64.getDecoder().decode(ed25519.split(" ")[1]) + byteArrayOf(0, 1),
                        ) to 1,
            )
        for ((content, line) in cases) {
            for (setting in Setting.entries) {
                val message: String = refused(content, setting)
                assertTrue(message.startsWith("${setting.displayName}, line $line: "), message)
                val offending: String = content.lines()[line - 1]
                if (offending !in SshTrustedKeyParser.SUPPORTED_KEY_TYPES) {
                    assertFalse(message.contains(offending), message)
                }
                offending
                    .split(" ")
                    .filter { it.length > 20 }
                    .forEach { assertFalse(message.contains(it), message) }
            }
        }
    }

    @Test
    fun `a private key pasted into the setting is refused without being quoted`() {
        val privateKey: String = SshTestFixture.PrivateKeys.openSsh(key("user", ED25519))
        val message: String = refused(privateKey)
        assertTrue(message.startsWith("Trusted Host Keys, line 1: "), message)
        assertTrue(message.contains("PEM block"), message)
        privateKey.lines().filter { it.isNotBlank() }.forEach { assertFalse(message.contains(it)) }
    }

    @Test
    fun `a revoked marker is refused`() {
        for (setting in Setting.entries) {
            val message: String = refused("$ed25519\n@revoked * $rsa", setting)
            assertTrue(message.startsWith("${setting.displayName}, line 2: "), message)
            assertTrue(message.contains("@revoked entries are not supported"), message)
        }
    }

    @Test
    fun `a line whose host field has a negated pattern is refused`() {
        // In a known_hosts file such a line is NOT for that host; here every line is trusted.
        for (hostField in listOf("!bastion.example.com", "*.example.com,!bastion.example.com")) {
            val message: String = refused("$ed25519\n$hostField $rsa")
            assertTrue(message.startsWith("Trusted Host Keys, line 2: "), message)
            assertTrue(message.contains("negated pattern ('!')"), message)
            assertFalse(message.contains("bastion.example.com"), message)
            val caMessage: String =
                refused("@cert-authority $hostField $ed25519", Setting.HOST_CA_KEYS)
            assertTrue(caMessage.contains("negated pattern ('!')"), caMessage)
        }
        // A bare key and a line for other hosts are what they were.
        assertEquals(
            2,
            SshTrustedKeyParser.parse("$ed25519\n*.example.com $rsa", Setting.HOST_KEYS).size,
        )
    }

    @Test
    fun `an unknown marker is refused`() {
        val message: String = refused("@something * $ed25519", Setting.HOST_CA_KEYS)
        assertTrue(message.contains("marker that is not supported"), message)
        assertFalse(message.contains("@something"), message)
    }

    @Test
    fun `a certificate pasted as a host key is refused`() {
        val certificate: String =
            SshTestFixture.certificateLine(
                SshTestFixture.certificate(key("ca"), key("host").public),
            )
        assertTrue(certificate.startsWith("ssh-ed25519-cert-v01@openssh.com "))
        for (content in listOf(certificate, "bastion.example.com $certificate")) {
            val message: String = refused(content)
            assertTrue(message.contains("this is a host certificate, not a host key"), message)
            assertTrue(message.contains("Trusted Host CA Keys"), message)
        }
        // A certificate under the name of a plain key type is no better.
        val disguised = "ssh-ed25519 ${certificate.split(" ")[1]}"
        assertTrue(refused(disguised).contains("cannot be decoded"))
        // And a CA is not given as a certificate either.
        val asCa: String = refused(certificate, Setting.HOST_CA_KEYS)
        assertTrue(asCa.contains("given by its plain public key"), asCa)
    }

    @Test
    fun `a cert-authority line in the host keys setting points to the CA setting`() {
        val message: String = refused("$ed25519\n@cert-authority *.example.com $ca")
        assertTrue(message.startsWith("Trusted Host Keys, line 2: "), message)
        assertTrue(message.contains("into the Trusted Host CA Keys setting"), message)
    }

    @Test
    fun `the CA setting takes bare keys and cert-authority lines and ignores their hosts`() {
        val rsaCa: String = publicKeyLine(key("ca", RSA))
        val content =
            """
            # host certificate authorities
            $ca ca@example.com
            @cert-authority *.example.com,10.* $rsaCa
            @cert-authority $ca
            """
                .trimIndent()
        val material: SshTrustedHostMaterial = SshTrustedHostMaterial.parse(null, content)
        assertTrue(material.hostKeys.isEmpty())
        assertKeys(
            listOf(key("ca").public, key("ca", RSA).public, key("ca").public),
            material.caKeys,
        )
        assertEquals(
            listOf("ssh-ed25519 ", "ssh-rsa ", "ssh-ed25519 ").zip(material.caKeys).map {
                it.first + SshTestFixture.fingerprint(it.second)
            },
            material.caKeyDescriptions,
        )
    }

    @Test
    fun `a known_hosts line without the cert-authority marker is refused in the CA setting`() {
        // It is a host key line, for instance ssh-keyscan output pasted into the wrong setting.
        for (content in
            listOf(
                "bastion.example.com $ed25519",
                "[bastion.example.com]:2222 $rsa",
                "${SshTestFixture.hashedHost("bastion.example.com")} $ed25519",
            )) {
            val message: String = refused(content, Setting.HOST_CA_KEYS)
            assertTrue(message.startsWith("Trusted Host CA Keys, line 1: "), message)
            assertTrue(message.contains("into the Trusted Host Keys setting"), message)
            assertFalse(message.contains("bastion.example.com"), message)
            // The same line is a host key in the other setting.
            assertEquals(1, SshTrustedKeyParser.parse(content, Setting.HOST_KEYS).size)
        }
    }

    @Test
    fun `key types that are not supported are named`() {
        // A syntactically fine line whose key type is recognized but not accepted.
        for (type in listOf("ssh-dss", "sk-ssh-ed25519@openssh.com")) {
            val message: String = refused("$type ${ed25519.split(" ")[1]}")
            assertTrue(message.contains("keys of type $type are not supported"), message)
        }
    }

    @Test
    fun `fingerprints are the SHA256 fingerprints that ssh-keygen prints`() {
        val material: SshTrustedHostMaterial = SshTrustedHostMaterial.parse("$ed25519\n$rsa", ca)
        assertEquals(
            listOf(
                "ssh-ed25519 ${SshTestFixture.fingerprint(key("host", ED25519))}",
                "ssh-rsa ${SshTestFixture.fingerprint(key("host", RSA))}",
            ),
            material.hostKeyDescriptions,
        )
        material.hostKeyDescriptions.forEach {
            assertTrue(it.split(" ")[1].matches(Regex("SHA256:[A-Za-z0-9+/]{43}")), it)
        }
    }
}
