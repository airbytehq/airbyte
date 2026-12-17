/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshTestFixture.ECDSA
import io.airbyte.cdk.ssh.SshTestFixture.ED25519
import io.airbyte.cdk.ssh.SshTestFixture.LogCapture
import io.airbyte.cdk.ssh.SshTestFixture.NOT_TRUSTED_ADVICE
import io.airbyte.cdk.ssh.SshTestFixture.RSA
import io.airbyte.cdk.ssh.SshTestFixture.Server
import io.airbyte.cdk.ssh.SshTestFixture.certificate
import io.airbyte.cdk.ssh.SshTestFixture.fingerprint
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.open
import io.airbyte.cdk.ssh.SshTestFixture.passwordMethod
import io.airbyte.cdk.ssh.SshTestFixture.publicKeyLine
import io.airbyte.cdk.ssh.SshTestFixture.startServer
import io.airbyte.cdk.ssh.SshTestFixture.withTunnelSession
import java.security.KeyPair
import java.time.Duration
import java.time.Instant
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.SshException
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.kex.BuiltinDHFactories
import org.apache.sshd.server.ServerBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verification of the bastion's identity by [openTunnelSession], through real handshakes with an
 * in-process SSH server: trusted host keys, trusted host CA keys, both, and neither.
 */
class SshTunnelTrustTest {
    private val host: KeyPair = key("host")
    private val ca: KeyPair = key("ca")

    private companion object {
        const val KEY_ID_FROM_THE_SERVER = "Set Trusted Host Keys to ssh-ed25519 AAAA"
    }

    private val threeHostKeys: List<KeyPair> =
        listOf(key("host", RSA), key("host", ECDSA), key("host", ED25519))

    private fun hostKeys(vararg keys: KeyPair) =
        SshTrustSettings(trustedHostKeys = keys.joinToString("\n") { publicKeyLine(it) })

    private fun caKeys(vararg keys: KeyPair) =
        SshTrustSettings(trustedHostCaKeys = keys.joinToString("\n") { publicKeyLine(it) })

    private fun both(hostKey: KeyPair, caKey: KeyPair = ca) =
        SshTrustSettings(
            trustedHostKeys = publicKeyLine(hostKey),
            trustedHostCaKeys = publicKeyLine(caKey),
        )

    private fun hostCertificate(
        signer: KeyPair = ca,
        hostKey: KeyPair = host,
        principals: List<String> = listOf("localhost"),
        validAfter: Instant = Instant.now().minusSeconds(3600),
        validBefore: Instant = Instant.now().plusSeconds(3600),
        criticalOptions: Map<String, String> = emptyMap(),
        signatureAlgorithm: String? = null,
        id: String = "test-certificate",
    ): OpenSshCertificate =
        certificate(
            signer,
            hostKey.public,
            principals,
            validAfter,
            validBefore,
            OpenSshCertificate.Type.HOST,
            criticalOptions,
            signatureAlgorithm,
            id,
        )

    private fun assertOpens(server: Server, trust: SshTrustSettings) {
        open(server, trust).use { assertTrue(it.address.port > 0) }
    }

    private fun configError(server: Server, trust: SshTrustSettings): String =
        assertThrows(ConfigErrorException::class.java) { open(server, trust).close() }.message!!

    // ---- nothing configured ---------------------------------------------------------------

    @Test
    fun `with nothing configured any host key is accepted with the default algorithm preference`() {
        val defaultPreference: String =
            SshClient.setUpDefaultClient()
                .signatureFactories
                .map { it.name }
                .first { !it.endsWith("-cert-v01@openssh.com") }
        startServer(threeHostKeys).use { server ->
            assertOpens(server, SshTrustSettings.NONE)
            assertOpens(server, SshTrustSettings(trustedHostKeys = " \n\t\n"))
            assertEquals(listOf(defaultPreference, defaultPreference), server.hostKeyAlgorithms)
            // Comment lines without a key are a mistake, not "nothing configured".
            val sessions: Int = server.sessions.get()
            val message: String =
                configError(server, SshTrustSettings(trustedHostKeys = "# no key"))
            assertTrue(message.contains("no public key was found"), message)
            assertEquals(sessions, server.sessions.get())
        }
    }

    @Test
    fun `with nothing configured a host certificate from any CA is accepted`() {
        val certificate: OpenSshCertificate = hostCertificate(signer = key("any-ca"))
        startServer(listOf(host), listOf(certificate)).use { server ->
            assertOpens(server, SshTrustSettings.NONE)
            assertEquals(listOf("ssh-ed25519-cert-v01@openssh.com"), server.hostKeyAlgorithms)
        }
    }

    @Test
    fun `with nothing configured one warning with the fingerprint is logged per tunnel session`() {
        startServer(listOf(host)).use { server ->
            LogCapture().use { logs ->
                fun warnings(): List<String> =
                    logs.warnings().filter { it.contains("is not verified") }
                open(server).use {
                    assertEquals(1, warnings().size)
                    // The verifier runs again on every key re-exchange; the warning does not.
                    server.reExchangeKeys()
                    server.reExchangeKeys()
                    assertEquals(3, server.hostKeyAlgorithms.size)
                    assertEquals(
                        listOf(
                            "The identity of the SSH bastion is not verified: it presented the " +
                                "host key ssh-ed25519 ${fingerprint(host)} and no trusted host " +
                                "key is configured. Set Trusted Host Keys to pin it.",
                        ),
                        warnings(),
                    )
                }
                // One per tunnel session.
                open(server).use { assertEquals(2, warnings().size) }
            }
        }
    }

    @Test
    fun `with a trust setting no warning is logged`() {
        startServer(listOf(host)).use { server ->
            LogCapture().use { logs ->
                assertOpens(server, hostKeys(host))
                assertTrue(logs.warnings().isEmpty(), logs.warnings().toString())
            }
        }
    }

    @Test
    fun `the public entry points open a tunnel without any trust setting`() {
        startServer(listOf(host)).use { server ->
            withTunnelSession(passwordMethod(server)) { assertTrue(it.address.port > 0) }
        }
        withTunnelSession(SshNoTunnelMethod) {
            assertEquals("db.internal", it.address.hostString)
            assertEquals(5432, it.address.port)
        }
        assertEquals(
            "db.internal:5432",
            startTunnelAndGetEndpoint(SshNoTunnelMethod, "db.internal", 5432),
        )
    }

    @Test
    fun `the trust settings of the tunnel method reach the tunnel through the public entry point`() {
        val other: KeyPair = key("other")
        startServer(listOf(host)).use { server ->
            val refused: ConfigErrorException =
                assertThrows(ConfigErrorException::class.java) {
                    withTunnelSession(
                        passwordMethod(server).copy(trustedHostKeys = publicKeyLine(other)),
                    ) {}
                }
            assertTrue(refused.message!!.contains(fingerprint(host)), refused.message)
            assertTrue(refused.message!!.contains(fingerprint(other)), refused.message)
            withTunnelSession(passwordMethod(server).copy(trustedHostKeys = publicKeyLine(host))) {
                assertTrue(it.address.port > 0)
            }
        }
        startServer(listOf(host), listOf(hostCertificate())).use { server ->
            assertThrows(ConfigErrorException::class.java) {
                withTunnelSession(
                    passwordMethod(server).copy(trustedHostCaKeys = publicKeyLine(other)),
                ) {}
            }
            withTunnelSession(passwordMethod(server).copy(trustedHostCaKeys = publicKeyLine(ca))) {
                assertTrue(it.address.port > 0)
            }
        }
    }

    @Test
    fun `with nothing configured a host certificate that is not valid is a config error`() {
        // As before, such a bastion cannot be reached without a trust setting: the certificate
        // is asked for first, and it is refused. The failure says what to do.
        val certificate: OpenSshCertificate = hostCertificate(principals = listOf("elsewhere"))
        startServer(listOf(host), listOf(certificate)).use { server ->
            val message: String = configError(server, SshTrustSettings.NONE)
            assertTrue(
                message.contains("none of its principals matches the configured tunnel host"),
                message,
            )
            assertTrue(
                message.contains(
                    "Neither Trusted Host Keys nor Trusted Host CA Keys is configured. To " +
                        "verify the bastion by its plain host key instead, set Trusted Host Keys.",
                ),
                message,
            )
        }
    }

    // ---- trusted host keys ----------------------------------------------------------------

    @Test
    fun `a trusted host key of every key type is accepted`() {
        for ((type, algorithm) in
            listOf(
                ED25519 to "ssh-ed25519",
                RSA to "rsa-sha2-512",
                ECDSA to "ecdsa-sha2-nistp256",
            )) {
            startServer(listOf(key("host", type))).use { server ->
                assertOpens(server, hostKeys(key("host", type)))
                assertEquals(listOf(algorithm), server.hostKeyAlgorithms)
            }
        }
    }

    @Test
    fun `ssh-keyscan output pasted as it is is accepted`() {
        startServer(threeHostKeys).use { server ->
            val keyscan: String =
                threeHostKeys.joinToString("\n") {
                    "# localhost:${server.port} SSH-2.0-APACHE-SSHD-2.20.0\n" +
                        "[localhost]:${server.port} ${publicKeyLine(it)}"
                } + "\n"
            assertOpens(server, SshTrustSettings(trustedHostKeys = keyscan))
        }
    }

    @Test
    fun `a host key that is not trusted is a config error with both fingerprints`() {
        startServer(listOf(host)).use { server ->
            assertEquals(
                "The SSH bastion is not trusted: the host key is not one of the trusted host " +
                    "keys. It presented the host key ssh-ed25519 ${fingerprint(host)}. Expected " +
                    "one of the Trusted Host Keys (ssh-ed25519 ${fingerprint(key("stranger"))}, " +
                    "ssh-rsa ${fingerprint(key("stranger", RSA))})." +
                    NOT_TRUSTED_ADVICE,
                configError(server, hostKeys(key("stranger"), key("stranger", RSA))),
            )
        }
    }

    @Test
    fun `a host key refusal is the library's code 9 failure underneath`() {
        startServer(listOf(host)).use { server ->
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    open(server, hostKeys(key("stranger"))).close()
                }
            val cause = assertInstanceOf(SshException::class.java, error.cause)
            assertEquals("Server key did not validate", cause.message)
            assertEquals(SshConstants.SSH2_DISCONNECT_HOST_KEY_NOT_VERIFIABLE, cause.disconnectCode)
            // The bastion was not given a chance to see a password or a key.
            assertTrue(server.userNames.isEmpty())
        }
    }

    @Test
    fun `a bastion with several host keys presents the one of the trusted type`() {
        startServer(threeHostKeys).use { server ->
            for ((type, algorithm) in
                listOf(
                    ED25519 to "ssh-ed25519",
                    RSA to "rsa-sha2-512",
                    ECDSA to "ecdsa-sha2-nistp256",
                )) {
                server.hostKeyAlgorithms.clear()
                assertOpens(server, hostKeys(key("host", type)))
                assertEquals(listOf(algorithm), server.hostKeyAlgorithms)
            }
        }
    }

    @Test
    fun `a bastion without a key of the trusted type still presents its key`() {
        // The algorithms are reordered, not restricted: the refusal can name what was presented.
        startServer(listOf(key("host", RSA))).use { server ->
            val message: String = configError(server, hostKeys(host))
            assertTrue(
                message.contains(
                    "It presented the host key ssh-rsa ${fingerprint(key("host", RSA))}. " +
                        "Expected one of the Trusted Host Keys (ssh-ed25519 ${fingerprint(host)}).",
                ),
                message,
            )
        }
    }

    @Test
    fun `a trusted host key works when the bastion also has a host certificate`() {
        // The certificate is for another name. It is not asked for: with trusted host keys only
        // the client does not offer the certificate algorithms.
        val certificate: OpenSshCertificate = hostCertificate(principals = listOf("elsewhere"))
        startServer(listOf(host), listOf(certificate)).use { server ->
            assertOpens(server, hostKeys(host))
            assertEquals(listOf("ssh-ed25519"), server.hostKeyAlgorithms)
            assertTrue(configError(server, hostKeys(key("stranger"))).contains(fingerprint(host)))
        }
    }

    @Test
    fun `a malformed trust setting is a config error before anything is sent to the bastion`() {
        startServer(listOf(host)).use { server ->
            assertEquals(
                "Trusted Host Keys, line 2: the ssh-ed25519 key cannot be decoded. Check that " +
                    "the whole line was copied.",
                configError(
                    server,
                    SshTrustSettings(
                        trustedHostKeys =
                            publicKeyLine(host) + "\n" + publicKeyLine(host).dropLast(9),
                    ),
                ),
            )
            assertTrue(
                configError(server, SshTrustSettings(trustedHostCaKeys = "@revoked * x y"))
                    .startsWith("Trusted Host CA Keys, line 1: "),
            )
            assertEquals(0, server.sessions.get())
        }
    }

    // ---- trusted host CA keys -------------------------------------------------------------

    @Test
    fun `a host certificate from a trusted CA is accepted`() {
        val cases: List<Triple<KeyPair, KeyPair, String>> =
            listOf(
                Triple(
                    key("host", ED25519),
                    key("ca", ED25519),
                    "ssh-ed25519-cert-v01@openssh.com",
                ),
                Triple(key("host", RSA), key("ca", ECDSA), "rsa-sha2-512-cert-v01@openssh.com"),
                Triple(
                    key("host", ECDSA),
                    key("ca", RSA),
                    "ecdsa-sha2-nistp256-cert-v01@openssh.com",
                ),
            )
        for ((hostKey, caKey, algorithm) in cases) {
            val certificate: OpenSshCertificate = hostCertificate(signer = caKey, hostKey = hostKey)
            startServer(listOf(hostKey), listOf(certificate)).use { server ->
                assertOpens(server, caKeys(key("unrelated-ca"), caKey))
                assertOpens(
                    server,
                    SshTrustSettings(
                        trustedHostCaKeys = "@cert-authority *.example.com ${publicKeyLine(caKey)}",
                    ),
                )
                assertEquals(listOf(algorithm, algorithm), server.hostKeyAlgorithms)
            }
        }
    }

    @Test
    fun `a host certificate from another CA is a config error with the fingerprints`() {
        val certificate: OpenSshCertificate = hostCertificate(signer = key("other-ca"))
        startServer(listOf(host), listOf(certificate)).use { server ->
            assertEquals(
                "The SSH bastion is not trusted: the host certificate is signed by a CA that is " +
                    "not one of the trusted host CA keys. It presented a host certificate for " +
                    "the host key ssh-ed25519 ${fingerprint(host)}, signed by the CA " +
                    "ssh-ed25519 ${fingerprint(key("other-ca"))}. Expected a host certificate " +
                    "signed by one of the Trusted Host CA Keys (ssh-ed25519 ${fingerprint(ca)})." +
                    NOT_TRUSTED_ADVICE,
                configError(server, caKeys(ca)),
            )
            assertTrue(server.userNames.isEmpty())
        }
    }

    @Test
    fun `a host certificate with a SHA-1 CA signature is a config error`() {
        // The library accepts it; the verifier does not.
        val rsaCa: KeyPair = key("ca", RSA)
        val certificate: OpenSshCertificate =
            hostCertificate(signer = rsaCa, signatureAlgorithm = "ssh-rsa")
        startServer(listOf(host), listOf(certificate)).use { server ->
            assertOpens(server, SshTrustSettings.NONE)
            val message: String = configError(server, caKeys(rsaCa))
            assertTrue(
                message.contains("signed with the SHA-1 algorithm ssh-rsa, which is not allowed"),
                message,
            )
            assertTrue(message.contains("signed by the CA ssh-rsa ${fingerprint(rsaCa)}"), message)
        }
    }

    @Test
    fun `a plain host key is a config error when only a CA is trusted`() {
        startServer(listOf(host)).use { server ->
            assertEquals(
                "The SSH bastion is not trusted: the bastion presented a plain host key, not a " +
                    "host certificate, and only trusted host CA keys are configured. It " +
                    "presented the host key ssh-ed25519 ${fingerprint(host)}. Expected a host " +
                    "certificate signed by one of the Trusted Host CA Keys (ssh-ed25519 " +
                    "${fingerprint(ca)})." +
                    NOT_TRUSTED_ADVICE,
                configError(server, caKeys(ca)),
            )
        }
    }

    @Test
    fun `a host certificate that is not valid in itself is a config error with its reason`() {
        val now: Instant = Instant.now()
        val cases: List<Pair<OpenSshCertificate, String>> =
            listOf(
                hostCertificate(
                    validAfter = now.minusSeconds(7200),
                    validBefore = now.minusSeconds(3600),
                    id = KEY_ID_FROM_THE_SERVER,
                ) to "it is expired or not valid yet",
                hostCertificate(
                    validAfter = now.plusSeconds(3600),
                    validBefore = now.plusSeconds(7200),
                    id = "not-yet-valid",
                ) to "it is expired or not valid yet",
                hostCertificate(principals = listOf("elsewhere.example.com")) to
                    "none of its principals matches the configured tunnel host",
                hostCertificate(principals = emptyList()) to "it names no principal",
                hostCertificate(criticalOptions = mapOf("force-command" to "/bin/true")) to
                    "it has critical options, which are not supported",
            )
        for ((certificate, reason) in cases) {
            startServer(listOf(host), listOf(certificate)).use { server ->
                val error =
                    assertThrows(ConfigErrorException::class.java) {
                        open(server, caKeys(ca)).close()
                    }
                val message: String = error.message!!
                assertTrue(
                    message.startsWith(
                        "The SSH bastion presented a host certificate that was refused: $reason. ",
                    ),
                    message,
                )
                // What the certificate says about itself is the server's text, and is not in
                // the message.
                assertFalse(message.contains("AAAA"), message)
                assertFalse(message.contains("elsewhere"), message)
                assertFalse(message.contains("force-command"), message)
                assertTrue(
                    message.contains(
                        "Expected a host certificate signed by one of the Trusted Host CA Keys " +
                            "(ssh-ed25519 ${fingerprint(ca)}).",
                    ),
                    message,
                )
                // The verifier refused it, as it refuses a key: the library does not check
                // certificates itself.
                assertEquals(
                    SshConstants.SSH2_DISCONNECT_HOST_KEY_NOT_VERIFIABLE,
                    assertInstanceOf(SshException::class.java, error.cause).disconnectCode,
                )
                assertTrue(server.userNames.isEmpty())
            }
        }
    }

    @Test
    fun `a tunnel host typed with capitals matches the principals of a host certificate`() {
        // The host is dialled in lower case, as OpenSSH does, and principals are compared with
        // the dialled name.
        startServer(listOf(host), listOf(hostCertificate(principals = listOf("localhost")))).use {
            server ->
            for (typed in listOf("LOCALHOST", " LocalHost ")) {
                open(server, caKeys(ca), passwordMethod(server, host = typed)).use {
                    assertTrue(it.address.port > 0)
                }
            }
        }
    }

    // ---- both settings --------------------------------------------------------------------

    @Test
    fun `with both settings a certificate that is not acceptable falls back to a trusted host key`() {
        val notAcceptable: List<OpenSshCertificate> =
            listOf(
                // Not valid in themselves.
                hostCertificate(principals = listOf("elsewhere.example.com")),
                hostCertificate(validBefore = Instant.now().minusSeconds(60)),
                // Valid, and not from a trusted CA or not signed as a trusted CA must sign.
                hostCertificate(signer = key("other-ca")),
                hostCertificate(signer = key("ca", RSA), signatureAlgorithm = "ssh-rsa"),
            )
        for (certificate in notAcceptable) {
            startServer(listOf(host), listOf(certificate)).use { server ->
                assertOpens(server, both(host))
                // The certificate was asked for, since a CA is trusted.
                assertEquals(listOf("ssh-ed25519-cert-v01@openssh.com"), server.hostKeyAlgorithms)
                // The fallback is to trusted host keys only.
                val message: String = configError(server, both(key("stranger")))
                assertTrue(message.startsWith("The SSH bastion is not trusted: "), message)
                assertTrue(
                    message.contains("host key is not one of the trusted host keys"),
                    message,
                )
                assertTrue(message.contains("host key ssh-ed25519 ${fingerprint(host)}"), message)
                assertTrue(server.userNames.all { it == SshTestFixture.USER })
                assertEquals(1, server.userNames.size)
            }
        }
    }

    @Test
    fun `with both settings a valid certificate or a trusted plain key is enough`() {
        startServer(listOf(host), listOf(hostCertificate())).use { server ->
            assertOpens(server, both(key("stranger")))
            assertOpens(server, both(host, key("other-ca")))
        }
        startServer(listOf(host)).use { server ->
            assertOpens(server, both(host))
            assertTrue(configError(server, both(key("stranger"))).contains(fingerprint(host)))
        }
    }

    // ---- key re-exchange ------------------------------------------------------------------

    @Test
    fun `a key re-exchange presents the trusted host key again`() {
        startServer(threeHostKeys).use { server ->
            open(server, hostKeys(key("host", RSA))).use {
                server.reExchangeKeys()
                server.reExchangeKeys()
                assertEquals(List(3) { "rsa-sha2-512" }, server.hostKeyAlgorithms)
                assertEquals(1, server.sshd.activeSessions.size)
            }
        }
    }

    @Test
    fun `a host key that changes at a key re-exchange ends the session`() {
        startServer(listOf(host)).use { server ->
            LogCapture().use { logs ->
                open(server, hostKeys(host)).use {
                    assertEquals(1, server.sshd.activeSessions.size)
                    server.hostKeys = listOf(key("replaced"))
                    assertThrows(Exception::class.java) { server.reExchangeKeys() }
                    val deadline: Long = System.nanoTime() + SshTestFixture.timeout.toNanos()
                    while (
                        server.sshd.activeSessions.isNotEmpty() && System.nanoTime() < deadline
                    ) {
                        Thread.sleep(20)
                    }
                    assertTrue(server.sshd.activeSessions.isEmpty())
                }
                assertEquals(
                    listOf(
                        "The SSH bastion is not trusted: the host key is not one of the trusted " +
                            "host keys. It presented the host key ssh-ed25519 " +
                            "${fingerprint(key("replaced"))}. Expected one of the Trusted Host " +
                            "Keys (ssh-ed25519 ${fingerprint(host)})." +
                            NOT_TRUSTED_ADVICE,
                    ),
                    logs.warnings(),
                )
            }
        }
    }

    // ---- group exchange -------------------------------------------------------------------

    private fun startGroupExchangeServer(
        hostKey: KeyPair,
        certificates: List<OpenSshCertificate> = emptyList(),
    ): Server =
        startServer(listOf(hostKey), certificates) {
            keyExchangeFactories = listOf(ServerBuilder.DH2KEX.apply(BuiltinDHFactories.dhgex256))
        }

    @Test
    fun `a bastion that only offers group exchange is verified by its plain host key`() {
        for (type in listOf(ED25519, RSA, ECDSA)) {
            startGroupExchangeServer(key("host", type)).use { server ->
                assertOpens(server, SshTrustSettings.NONE)
                assertOpens(server, hostKeys(key("host", type)))
                val message: String = configError(server, hostKeys(key("stranger", type)))
                assertTrue(message.contains(fingerprint(key("host", type))), message)
                assertTrue(configError(server, caKeys(ca)).contains("plain host key"))
            }
        }
    }

    @Test
    fun `a host certificate cannot be used with group exchange and is never accepted there`() {
        // The library's group exchange does not check host certificates and cannot verify their
        // signature either: the handshake fails before the verifier is asked. Not a bypass, and
        // not a configuration that works; a trusted plain host key does.
        for (signer in listOf(ca, key("other-ca"))) {
            val certificate: OpenSshCertificate = hostCertificate(signer = signer)
            startGroupExchangeServer(host, listOf(certificate)).use { server ->
                for (trust in listOf(caKeys(ca), both(host), both(key("stranger")))) {
                    val error =
                        assertThrows(RuntimeException::class.java) { open(server, trust).close() }
                    assertFalse(error is ConfigErrorException, error.toString())
                    assertInstanceOf(SshException::class.java, error.cause)
                }
                assertTrue(server.userNames.isEmpty())
                // With trusted host keys only, the plain key is asked for and verified.
                assertOpens(server, hostKeys(host))
                assertTrue(configError(server, hostKeys(key("stranger"))).contains("not trusted"))
            }
        }
    }

    // ---- principals are matched as patterns of * and ?, in bounded time -------------------

    @Test
    fun `principals are matched in bounded time, whatever is configured`() {
        // A pattern of one `?` and some other characters, which stand for themselves: it does
        // not match the tunnel host.
        val literal = "?\\E.+\\Q"
        // A long pattern: many `*?` pairs before an ending that never matches.
        val longPattern: String = "*?".repeat(2_000) + "!"
        for (principal in listOf(literal, longPattern)) {
            val unknownCa: KeyPair = key("unknown-ca")
            val certificate: OpenSshCertificate =
                hostCertificate(signer = unknownCa, principals = listOf(principal))
            startServer(listOf(host), listOf(certificate)).use { server ->
                assertTimeoutPreemptively(Duration.ofSeconds(10)) {
                    val noMatch = "none of its principals matches the configured tunnel host"
                    // Nothing configured: refused for its principals, as a certificate for
                    // another host is.
                    assertTrue(configError(server, SshTrustSettings.NONE).contains(noMatch))
                    // A trusted CA, alone or with a host key that is not the bastion's: refused.
                    assertTrue(configError(server, caKeys(ca)).contains(noMatch))
                    assertTrue(configError(server, caKeys(unknownCa)).contains(noMatch))
                    assertTrue(
                        configError(server, both(key("stranger"))).contains("not trusted"),
                    )
                    // Trusted host keys only: the certificate is not even asked for.
                    assertOpens(server, hostKeys(host))
                    assertEquals("ssh-ed25519", server.hostKeyAlgorithms.last())
                    assertTrue(
                        configError(server, hostKeys(key("stranger"))).contains("not trusted"),
                    )
                    // With both settings the plain key of the certificate is what counts.
                    assertOpens(server, both(host))
                }
                assertTrue(server.userNames.all { it == SshTestFixture.USER })
                // No thread of the SSH client is left at work on a pattern.
                val matching: List<String> =
                    Thread.getAllStackTraces()
                        .filterValues { stack ->
                            stack.any { it.className.startsWith("java.util.regex.") } &&
                                stack.any { it.className.startsWith("org.apache.sshd.") }
                        }
                        .keys
                        .map { it.name }
                assertEquals(emptyList<String>(), matching)
            }
        }
    }

    // ---- a key that the bastion cannot prove ----------------------------------------------

    @Test
    fun `a bastion that presents a trusted key without holding it is a config error`() {
        // The public key of the real bastion, and a private key that does not belong to it: what
        // somebody has who saw the host key and now answers in the bastion's place.
        val impostor = KeyPair(host.public, key("impostor").private)
        val expected = "Expected one of the Trusted Host Keys (ssh-ed25519 ${fingerprint(host)})."
        startServer(listOf(impostor)).use { server ->
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    open(server, hostKeys(host)).close()
                }
            assertEquals(
                "The SSH bastion could not prove that it holds the host key that it presented: " +
                    "its signature of the key exchange does not verify. $expected" +
                    NOT_TRUSTED_ADVICE,
                error.message,
            )
            assertEquals(
                SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED,
                assertInstanceOf(SshException::class.java, error.cause).disconnectCode,
            )
            assertTrue(server.userNames.isEmpty())
            // Without a trust setting nothing was promised, and the failure is what it was.
            val unverified = assertThrows(RuntimeException::class.java) { open(server).close() }
            assertFalse(unverified is ConfigErrorException, unverified.toString())
        }
        // The real host certificate, replayed by somebody who does not hold its key.
        startServer(listOf(impostor), listOf(hostCertificate())).use { server ->
            val message: String = configError(server, caKeys(ca))
            assertTrue(message.startsWith("The SSH bastion could not prove that it holds"), message)
            assertTrue(server.userNames.isEmpty())
        }
    }
}
