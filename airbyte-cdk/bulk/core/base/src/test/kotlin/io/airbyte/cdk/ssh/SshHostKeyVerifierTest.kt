/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ssh.SshTestFixture.ECDSA
import io.airbyte.cdk.ssh.SshTestFixture.ED25519
import io.airbyte.cdk.ssh.SshTestFixture.RSA
import io.airbyte.cdk.ssh.SshTestFixture.TamperedCertificate
import io.airbyte.cdk.ssh.SshTestFixture.certificate
import io.airbyte.cdk.ssh.SshTestFixture.fingerprint
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.publicKeyLine
import java.security.KeyPair
import java.security.PublicKey
import java.time.Duration
import java.time.Instant
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.kex.BuiltinDHFactories
import org.apache.sshd.core.CoreModuleProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [SshHostKeyVerifier] called directly, without a connection: the checks it makes itself, whatever
 * the library checked before handing a key over. The same rules through a real handshake are in
 * [SshTunnelTrustTest].
 */
class SshHostKeyVerifierTest {
    private val host: KeyPair = key("host")
    private val ca: KeyPair = key("ca")
    private val bastion = "bastion.example.com"

    private fun trust(vararg hostKeys: KeyPair, cas: List<KeyPair> = emptyList()) =
        SshTrustedHostMaterial.parse(
            hostKeys.joinToString("\n") { publicKeyLine(it) },
            cas.joinToString("\n") { publicKeyLine(it) },
        )

    private fun caOnly(vararg cas: KeyPair = arrayOf(ca)) = trust(cas = cas.toList())

    private fun hostCertificate(
        signer: KeyPair = ca,
        principals: List<String> = listOf(bastion),
        validAfter: Instant = Instant.now().minusSeconds(3600),
        validBefore: Instant = Instant.now().plusSeconds(3600),
        type: OpenSshCertificate.Type = OpenSshCertificate.Type.HOST,
        criticalOptions: Map<String, String> = emptyMap(),
        signatureAlgorithm: String? = null,
        hostKey: PublicKey = host.public,
    ): OpenSshCertificate =
        certificate(
            signer,
            hostKey,
            principals,
            validAfter,
            validBefore,
            type,
            criticalOptions,
            signatureAlgorithm,
        )

    private fun assertAccepted(decision: SshHostKeyDecision) {
        assertTrue(decision.accepted, decision.reason)
    }

    private fun assertRefused(decision: SshHostKeyDecision, reason: String) {
        assertFalse(decision.accepted, decision.reason)
        assertTrue(decision.reason.contains(reason), decision.reason)
    }

    // ---- trusted host keys ----------------------------------------------------------------

    @Test
    fun `a plain key is accepted only when it is one of the trusted host keys`() {
        for (type in listOf(ED25519, RSA, ECDSA)) {
            val verifier = SshHostKeyVerifier(trust(key("host", type), key("other", RSA)), bastion)
            val accepted: SshHostKeyDecision = verifier.decide(key("host", type).public)
            assertAccepted(accepted)
            assertEquals("$type ${fingerprint(key("host", type))}", accepted.presentedKey)
            assertNull(accepted.presentedCertificateCa)

            val refused: SshHostKeyDecision = verifier.decide(key("stranger", type).public)
            assertRefused(refused, "the host key is not one of the trusted host keys")
            assertEquals("$type ${fingerprint(key("stranger", type))}", refused.presentedKey)
        }
    }

    @Test
    fun `a trusted host key does not vouch for a certificate that it signed`() {
        // What RequiredServerKeyVerifier(key) gets wrong: the trusted host key used as a CA.
        val verifier = SshHostKeyVerifier(trust(host), bastion)
        val signedByHostKey: OpenSshCertificate =
            hostCertificate(signer = host, hostKey = key("stranger").public)
        assertRefused(verifier.decide(signedByHostKey), "no trusted host CA key is configured")
    }

    @Test
    fun `with trusted host keys only, a certificate counts as its plain key`() {
        val verifier = SshHostKeyVerifier(trust(host), bastion)
        val decision: SshHostKeyDecision = verifier.decide(hostCertificate(signer = key("any-ca")))
        assertAccepted(decision)
        assertEquals("it is one of the trusted host keys", decision.reason)
    }

    // ---- trusted host CA keys -------------------------------------------------------------

    @Test
    fun `a valid host certificate from a trusted CA is accepted`() {
        val verifier = SshHostKeyVerifier(caOnly(), bastion)
        val decision: SshHostKeyDecision = verifier.decide(hostCertificate())
        assertAccepted(decision)
        // Fingerprints are those of the certified key and of the CA key, not of the certificate.
        assertEquals("ssh-ed25519 ${fingerprint(host)}", decision.presentedKey)
        assertEquals("ssh-ed25519 ${fingerprint(ca)}", decision.presentedCertificateCa)
        assertNotEquals(fingerprint(host), KeyUtils.getFingerPrint(hostCertificate()))
    }

    @Test
    fun `every CA key type and allowed signature algorithm is accepted`() {
        val cases: List<Pair<KeyPair, String?>> =
            listOf(
                key("ca", ED25519) to null,
                key("ca", ECDSA) to null,
                key("ca", RSA) to null,
                key("ca", RSA) to "rsa-sha2-256",
                key("ca", RSA) to "rsa-sha2-512",
            )
        for ((caKey, algorithm) in cases) {
            for (hostKeyType in listOf(ED25519, RSA, ECDSA)) {
                val certificate: OpenSshCertificate =
                    hostCertificate(
                        signer = caKey,
                        signatureAlgorithm = algorithm,
                        hostKey = key("host", hostKeyType).public,
                    )
                assertTrue(
                    certificate.signatureAlgorithm in
                        SshHostKeyVerifier.ALLOWED_CA_SIGNATURE_ALGORITHMS,
                )
                assertAccepted(SshHostKeyVerifier(caOnly(caKey), bastion).decide(certificate))
            }
        }
    }

    @Test
    fun `a plain key is refused when only a CA is trusted`() {
        val verifier = SshHostKeyVerifier(caOnly(), bastion)
        assertRefused(
            verifier.decide(host.public),
            "the bastion presented a plain host key, not a host certificate",
        )
        // The CA key itself is not a host key either.
        assertRefused(verifier.decide(ca.public), "the bastion presented a plain host key")
    }

    @Test
    fun `a certificate from another CA is refused`() {
        val verifier = SshHostKeyVerifier(caOnly(), bastion)
        val decision: SshHostKeyDecision =
            verifier.decide(hostCertificate(signer = key("other-ca")))
        assertRefused(decision, "signed by a CA that is not one of the trusted host CA keys")
        assertEquals("ssh-ed25519 ${fingerprint(host)}", decision.presentedKey)
        assertEquals("ssh-ed25519 ${fingerprint(key("other-ca"))}", decision.presentedCertificateCa)
    }

    @Test
    fun `a certificate that claims a trusted CA key without its signature is refused`() {
        val forged =
            TamperedCertificate(hostCertificate(signer = key("other-ca")), caKey = ca.public)
        assertRefused(
            SshHostKeyVerifier(caOnly(), bastion).decide(forged),
            "its CA signature does not verify",
        )
    }

    @Test
    fun `a certificate signed by a certificate is refused`() {
        val intermediate: OpenSshCertificate = hostCertificate(hostKey = key("intermediate").public)
        val chained = TamperedCertificate(hostCertificate(), caKey = intermediate)
        assertRefused(
            SshHostKeyVerifier(caOnly(), bastion).decide(chained),
            "signed by a certificate, not by a CA key",
        )
    }

    @Test
    fun `a SHA-1 ssh-rsa CA signature is refused`() {
        val rsaCa: KeyPair = key("ca", RSA)
        val sha1: OpenSshCertificate =
            hostCertificate(signer = rsaCa, signatureAlgorithm = "ssh-rsa")
        assertEquals("ssh-rsa", sha1.signatureAlgorithm)
        assertRefused(
            SshHostKeyVerifier(caOnly(rsaCa), bastion).decide(sha1),
            "signed with the SHA-1 algorithm ssh-rsa, which is not allowed",
        )
    }

    @Test
    fun `a signature algorithm name that the server made up is not repeated`() {
        // The name is read from the certificate before anything is verified, and a name that the
        // library does not know cannot fit the CA key.
        val madeUp =
            TamperedCertificate(
                hostCertificate(),
                signatureAlgorithm = "x\nSet Trusted Host CA Keys to ssh-ed25519 AAAA",
            )
        val decision: SshHostKeyDecision = SshHostKeyVerifier(caOnly(), bastion).decide(madeUp)
        assertRefused(decision, "its signature algorithm does not fit its CA key")
        assertTrue(decision.invalidCertificate)
        assertFalse(decision.reason.contains("AAAA"), decision.reason)
    }

    @Test
    fun `a signature algorithm that does not fit the CA key is refused`() {
        val mismatched = TamperedCertificate(hostCertificate(), signatureAlgorithm = "rsa-sha2-512")
        assertRefused(
            SshHostKeyVerifier(caOnly(), bastion).decide(mismatched),
            "does not fit its CA key",
        )
    }

    @Test
    fun `a user certificate is refused`() {
        assertRefused(
            SshHostKeyVerifier(caOnly(), bastion)
                .decide(hostCertificate(type = OpenSshCertificate.Type.USER)),
            "a user certificate, not a host certificate",
        )
    }

    @Test
    fun `an expired certificate and one that is not valid yet are refused`() {
        val verifier = SshHostKeyVerifier(caOnly(), bastion)
        val now: Instant = Instant.now()
        val expired: OpenSshCertificate =
            hostCertificate(
                validAfter = now.minusSeconds(7200),
                validBefore = now.minusSeconds(3600),
            )
        val notYetValid: OpenSshCertificate =
            hostCertificate(validAfter = now.plusSeconds(3600), validBefore = now.plusSeconds(7200))
        assertRefused(verifier.decide(expired), "expired or not valid yet")
        assertRefused(verifier.decide(notYetValid), "expired or not valid yet")
    }

    @Test
    fun `principals are matched against the configured bastion host`() {
        fun decide(configuredHost: String, vararg principals: String): SshHostKeyDecision =
            SshHostKeyVerifier(caOnly(), configuredHost)
                .decide(hostCertificate(principals = principals.toList()))

        assertAccepted(decide(bastion, bastion))
        assertAccepted(decide(bastion, "other.example.com", bastion))
        assertAccepted(decide(bastion, "*.example.com"))
        assertAccepted(decide(bastion, "bastio?.example.com"))
        assertAccepted(decide("10.0.0.7", "10.0.0.7"))
        // The host name is lower-cased before matching, as OpenSSH does; principals are not.
        assertAccepted(decide("Bastion.Example.COM", bastion))
        val noMatch = "none of its principals matches the configured tunnel host"
        assertRefused(decide(bastion, "Bastion.Example.com"), noMatch)

        // What the certificate names is the server's text, and is not repeated.
        val refused: SshHostKeyDecision = decide(bastion, "localhost")
        assertEquals(noMatch, refused.reason)
        assertTrue(refused.invalidCertificate)
        assertRefused(decide(bastion, "*.example.org"), noMatch)
        assertRefused(decide(bastion, "bastion?.example.com"), noMatch)
        // A pattern is not a regular expression.
        assertRefused(decide("bastionXexample.com", "bastion.example.com"), noMatch)
        assertRefused(decide(bastion, ".*"), noMatch)
        assertRefused(decide(bastion, "bastion.example.com|x"), noMatch)
        // No address is looked up: the name does not stand for its address or the reverse.
        assertRefused(decide("localhost", "127.0.0.1"), noMatch)
        // An IPv6 address matches as it was typed and in the form the library compared with.
        assertAccepted(decide("::1", "::1"))
        assertAccepted(decide("::1", "0:0:0:0:0:0:0:1"))
        assertAccepted(decide("2001:DB8::7", "2001:db8:0:0:0:0:0:7"))
        assertAccepted(decide("2001:DB8::7", "2001:db8::7"))
        assertRefused(decide("::1", "::2"), noMatch)
    }

    @Test
    fun `a principal is matched as a pattern of stars and question marks, in place`() {
        fun matches(principal: String, host: String) =
            SshHostKeyVerifier.principalMatches(principal, host)
        assertTrue(matches("", ""))
        assertTrue(matches("*", ""))
        assertTrue(matches("*", "bastion.example.com"))
        assertTrue(matches("**", "x"))
        assertTrue(matches("b*n.*.com", "bastion.example.com"))
        assertTrue(matches("*.example.com", "a.b.example.com"))
        assertTrue(matches("bastion.example.com*", "bastion.example.com"))
        assertTrue(matches("???", "abc"))
        assertTrue(matches("a*b*c", "aXbXbXc"))
        assertTrue(matches("*a*a*a", "aaa"))
        assertFalse(matches("", "x"))
        assertFalse(matches("?", ""))
        assertFalse(matches("???", "ab"))
        assertFalse(matches("*.example.com", "example.com"))
        assertFalse(matches("a*b*c", "aXbXbX"))
        assertFalse(matches("*a*a*a*a", "aaa"))
        assertFalse(matches("bastion", "bastion.example.com"))
        // Other characters stand for themselves.
        assertTrue(matches("a.b", "a.b"))
        assertFalse(matches("a.b", "aXb"))
        assertTrue(matches("[a]+(b)|c\\d", "[a]+(b)|c\\d"))
        // A `*` or a `?` of the pattern is a wildcard also where the other side has the same.
        assertTrue(matches("*", "*a"))
        assertTrue(matches("a*", "a*b"))
        assertTrue(matches("?", "*"))
        assertFalse(matches("*b", "*a"))

        // A long pattern, many `*?` pairs and an ending that never matches, against a long host
        // name, is matched in bounded time; the limit leaves room for a slow machine and nothing
        // else.
        val longPattern: String = "*?".repeat(2_000) + "!"
        val longHost: String = "a".repeat(253)
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertFalse(matches(longPattern, longHost))
            assertTrue(matches("*?".repeat(100), longHost))
            assertFalse(matches("*?".repeat(254), longHost))
        }
    }

    @Test
    fun `a certificate without principals is refused`() {
        val verifier = SshHostKeyVerifier(caOnly(), bastion)
        assertRefused(verifier.decide(hostCertificate(principals = emptyList())), "no principal")
        assertRefused(verifier.decide(hostCertificate(principals = listOf(""))), "no principal")
    }

    @Test
    fun `a certificate with a critical option is refused`() {
        val certificate: OpenSshCertificate =
            hostCertificate(criticalOptions = mapOf("force-command" to "/bin/true"))
        assertRefused(
            SshHostKeyVerifier(caOnly(), bastion).decide(certificate),
            "it has critical options, which are not supported",
        )
    }

    // ---- both settings --------------------------------------------------------------------

    @Test
    fun `with both settings a certificate that is not acceptable falls back to its plain key`() {
        val trusted = SshHostKeyVerifier(trust(host, cas = listOf(ca)), bastion)
        val unacceptable: List<OpenSshCertificate> =
            listOf(
                hostCertificate(signer = key("other-ca")),
                hostCertificate(principals = listOf("elsewhere.example.com")),
                hostCertificate(validBefore = Instant.now().minusSeconds(60)),
            )
        for (certificate in unacceptable) {
            val decision: SshHostKeyDecision = trusted.decide(certificate)
            assertAccepted(decision)
            assertEquals("it is one of the trusted host keys", decision.reason)
        }
        // A valid certificate is accepted as a certificate.
        assertEquals(
            "it is a valid host certificate from a trusted CA",
            trusted.decide(hostCertificate()).reason,
        )
    }

    @Test
    fun `the fallback never accepts a key that is not a trusted host key`() {
        val verifier = SshHostKeyVerifier(trust(key("pinned"), cas = listOf(ca)), bastion)
        val refusedCertificates: List<Pair<OpenSshCertificate, String>> =
            listOf(
                hostCertificate(signer = key("other-ca")) to "signed by a CA that is not one",
                hostCertificate(principals = listOf("elsewhere.example.com")) to
                    "the host certificate was refused (none of its principals matches",
                hostCertificate(signer = key("other-ca"), hostKey = ca.public) to "signed by a CA",
            )
        for ((certificate, reason) in refusedCertificates) {
            val decision: SshHostKeyDecision = verifier.decide(certificate)
            assertRefused(decision, reason)
            assertRefused(decision, "and its host key is not one of the trusted host keys")
        }
        // The plain key by itself.
        assertRefused(verifier.decide(host.public), "not one of the trusted host keys")
        // A certificate for the trusted key, presented as the certified key, is not that key.
        val nested =
            TamperedCertificate(
                hostCertificate(signer = key("other-ca")),
                certifiedKey =
                    hostCertificate(signer = key("other-ca"), hostKey = key("pinned").public),
            )
        assertRefused(verifier.decide(nested), "not one of the trusted host keys")
    }

    // ---- nothing configured ---------------------------------------------------------------

    @Test
    fun `with nothing configured every plain key and every valid certificate is accepted`() {
        val verifier = SshHostKeyVerifier(SshTrustedHostMaterial.NONE, bastion)
        assertNull(verifier.lastDecision)
        assertTrue(verifier.verifyServerKey(null, null, host.public))
        assertEquals("ssh-ed25519 ${fingerprint(host)}", verifier.lastDecision!!.presentedKey)
        assertTrue(verifier.verifyServerKey(null, null, hostCertificate(signer = key("any-ca"))))
        assertEquals(
            "ssh-ed25519 ${fingerprint(key("any-ca"))}",
            verifier.lastDecision!!.presentedCertificateCa,
        )
        // As before, a SHA-1 CA signature is not refused where no CA is trusted anyway.
        val rsaCa: KeyPair = key("ca", RSA)
        assertAccepted(
            verifier.decide(hostCertificate(signer = rsaCa, signatureAlgorithm = "ssh-rsa")),
        )
    }

    @Test
    fun `with nothing configured a certificate is refused for what the library refused it for`() {
        val verifier = SshHostKeyVerifier(SshTrustedHostMaterial.NONE, bastion)
        val now: Instant = Instant.now()
        val anyCa: KeyPair = key("any-ca")
        val refused: List<Pair<OpenSshCertificate, String>> =
            listOf(
                hostCertificate(signer = anyCa, type = OpenSshCertificate.Type.USER) to
                    "it is a user certificate, not a host certificate",
                hostCertificate(signer = anyCa, validBefore = now.minusSeconds(60)) to
                    "it is expired or not valid yet",
                hostCertificate(signer = anyCa, validAfter = now.plusSeconds(3600)) to
                    "it is expired or not valid yet",
                TamperedCertificate(
                    hostCertificate(signer = anyCa),
                    signatureAlgorithm = "rsa-sha2-512",
                ) to "its signature algorithm does not fit its CA key",
                TamperedCertificate(hostCertificate(signer = anyCa), caKey = ca.public) to
                    "its CA signature does not verify",
                hostCertificate(signer = anyCa, principals = listOf("elsewhere.example.com")) to
                    "none of its principals matches the configured tunnel host",
                hostCertificate(signer = anyCa, principals = emptyList()) to
                    "it names no principal",
                hostCertificate(signer = anyCa, criticalOptions = mapOf("force-command" to "x")) to
                    "it has critical options, which are not supported",
            )
        for ((certificate, reason) in refused) {
            assertFalse(verifier.verifyServerKey(null, null, certificate), reason)
            val decision: SshHostKeyDecision = verifier.lastDecision!!
            assertEquals(reason, decision.reason)
            assertTrue(decision.invalidCertificate)
            assertEquals(
                "The SSH bastion presented a host certificate that was refused: $reason. " +
                    "Neither Trusted Host Keys nor Trusted Host CA Keys is configured. To verify " +
                    "the bastion by its plain host key instead, set Trusted Host Keys.",
                describeSshHostKeyRefusal(decision, emptyList(), emptyList()),
            )
        }
    }

    // ---- refusal message ------------------------------------------------------------------

    @Test
    fun `a refusal names what was presented and what was expected`() {
        val verifier = SshHostKeyVerifier(trust(key("pinned", RSA), cas = listOf(ca)), bastion)
        assertFalse(verifier.verifyServerKey(null, null, hostCertificate(signer = key("other-ca"))))
        assertEquals(
            "The SSH bastion is not trusted: the host certificate is signed by a CA that is not " +
                "one of the trusted host CA keys, and its host key is not one of the trusted " +
                "host keys. It presented a host certificate for the host key ssh-ed25519 " +
                "${fingerprint(host)}, signed by the CA ssh-ed25519 " +
                "${fingerprint(key("other-ca"))}. Expected one of the Trusted Host Keys " +
                "(ssh-rsa ${fingerprint(key("pinned", RSA))}) or a host certificate signed by " +
                "one of the Trusted Host CA Keys (ssh-ed25519 ${fingerprint(ca)}). An " +
                "unexpected host key can mean that the connection is intercepted: confirm the " +
                "new key with the administrator of the bastion before trusting it.",
            describeSshHostKeyRefusal(
                verifier.lastDecision!!,
                verifier.trustedHostKeys,
                verifier.trustedCaKeys,
            ),
        )
    }

    // ---- algorithm preference -------------------------------------------------------------

    private val defaults = SshClient.setUpDefaultClient().signatureFactories
    private val defaultNames: List<String> = defaults.map { it.name }

    private fun ordered(trust: SshTrustedHostMaterial): List<String> =
        orderSshHostKeyAlgorithms(trust, defaults).map { it.name }

    private fun isCertificateAlgorithm(name: String) = name.endsWith("-cert-v01@openssh.com")

    @Test
    fun `with nothing configured the algorithm preference is untouched`() {
        assertSame(defaults, orderSshHostKeyAlgorithms(SshTrustedHostMaterial.NONE, defaults))
        // The library default asks for host certificates first.
        assertTrue(isCertificateAlgorithm(defaultNames.first()))
    }

    @Test
    fun `with trusted host keys only, their algorithms come first and no certificate is asked for`() {
        val plainDefaults: List<String> = defaultNames.filterNot(::isCertificateAlgorithm)

        val ed25519First: List<String> = ordered(trust(key("host", ED25519)))
        assertEquals("ssh-ed25519", ed25519First.first())
        // Every plain algorithm is still offered, and no certificate algorithm is.
        assertEquals(plainDefaults.sorted(), ed25519First.sorted())
        assertTrue(ed25519First.none(::isCertificateAlgorithm))

        val rsaFirst: List<String> = ordered(trust(key("host", RSA)))
        val rsaAlgorithms: List<String> = plainDefaults.filter {
            KeyUtils.getCanonicalKeyType(it) == "ssh-rsa"
        }
        assertTrue(rsaAlgorithms.containsAll(listOf("rsa-sha2-512", "rsa-sha2-256")))
        assertEquals(rsaAlgorithms, rsaFirst.take(rsaAlgorithms.size))
        assertEquals(plainDefaults.sorted(), rsaFirst.sorted())

        val two: List<String> = ordered(trust(key("host", RSA), key("host", ED25519)))
        assertEquals(
            (rsaAlgorithms + "ssh-ed25519").toSet(),
            two.take(rsaAlgorithms.size + 1).toSet(),
        )
    }

    @Test
    fun `with a trusted CA the certificate algorithms stay first`() {
        val certificateDefaults: List<String> = defaultNames.filter(::isCertificateAlgorithm)
        assertEquals(defaultNames, ordered(caOnly()))
        val both: List<String> = ordered(trust(key("host", ED25519), cas = listOf(ca)))
        assertEquals(certificateDefaults, both.take(certificateDefaults.size))
        assertEquals("ssh-ed25519", both[certificateDefaults.size])
        assertEquals(defaultNames.sorted(), both.sorted())
    }

    // ---- key exchanges --------------------------------------------------------------------

    @Test
    fun `the key exchanges are the library's, by name and order, without its certificate check`() {
        val library: SshClient = SshClient.setUpDefaultClient()
        val libraryNames: List<String> = library.keyExchangeFactories.map { it.name }
        assertTrue(libraryNames.size > 10, libraryNames.toString())
        for (trust in
            listOf(
                SshTrustedHostMaterial.NONE,
                trust(host),
                caOnly(),
                trust(host, cas = listOf(ca)),
            )) {
            val client: SshClient = SshClient.setUpDefaultClient()
            client.trustBastion(trust, bastion)
            assertEquals(libraryNames, client.keyExchangeFactories.map { it.name })
            for (factory in client.keyExchangeFactories) {
                val dh: BuiltinDHFactories =
                    checkNotNull(BuiltinDHFactories.fromFactoryName(factory.name)) {
                        // A key exchange of a newer library that the wiring does not know keeps
                        // the library's certificate check: look at it before upgrading.
                        "unknown key exchange ${factory.name}"
                    }
                assertEquals(
                    !dh.isGroupExchange,
                    factory is CertificateBlindKeyExchangeFactory,
                    factory.name,
                )
            }
            // The library drops a certificate that it finds invalid only when it is told to;
            // nothing here tells it, because it no longer looks.
            assertTrue(CoreModuleProperties.ABORT_ON_INVALID_CERTIFICATE.getRequired(client))
        }
    }
}
