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
import java.time.Instant
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.core.CoreModuleProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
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
            "the CA signature of the host certificate does not verify",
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
        // The name is read from the certificate before anything is verified.
        val madeUp =
            TamperedCertificate(
                hostCertificate(),
                signatureAlgorithm = "x\nSet Trusted Host CA Keys to ssh-ed25519 AAAA",
            )
        val decision: SshHostKeyDecision = SshHostKeyVerifier(caOnly(), bastion).decide(madeUp)
        assertRefused(decision, "signed with an algorithm that is not allowed (allowed: ")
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
        assertRefused(decide(bastion, "Bastion.Example.com"), "not for bastion.example.com")

        assertRefused(decide(bastion, "localhost"), "is for [localhost], not for $bastion")
        assertRefused(decide(bastion, "*.example.org"), "not for $bastion")
        assertRefused(decide(bastion, "bastion?.example.com"), "not for $bastion")
        // A pattern is not a regular expression.
        assertRefused(decide("bastionXexample.com", "bastion.example.com"), "not for bastionx")
        assertRefused(decide(bastion, ".*"), "not for $bastion")
        // No address is looked up: the name does not stand for its address or the reverse.
        assertRefused(decide("localhost", "127.0.0.1"), "not for localhost")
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
            "has critical options, which are not supported: [force-command]",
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
                hostCertificate(principals = listOf("elsewhere.example.com")) to "not for",
                hostCertificate(signer = key("other-ca"), hostKey = ca.public) to "signed by a CA",
            )
        for ((certificate, reason) in refusedCertificates) {
            val decision: SshHostKeyDecision = verifier.decide(certificate)
            assertRefused(decision, reason)
            assertRefused(decision, "and its host key is not one of the trusted host keys")
        }
        // What the library hands over once it has dropped an invalid certificate: the plain key.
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
    fun `with nothing configured every key is accepted and described`() {
        val verifier = SshHostKeyVerifier(SshTrustedHostMaterial.NONE, bastion)
        assertNull(verifier.lastDecision)
        assertTrue(verifier.verifyServerKey(null, null, host.public))
        assertEquals("ssh-ed25519 ${fingerprint(host)}", verifier.lastDecision!!.presentedKey)
        assertTrue(verifier.verifyServerKey(null, null, hostCertificate(signer = key("any-ca"))))
        assertEquals(
            "ssh-ed25519 ${fingerprint(key("any-ca"))}",
            verifier.lastDecision!!.presentedCertificateCa,
        )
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
                "one of the Trusted Host CA Keys (ssh-ed25519 ${fingerprint(ca)}).",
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
    fun `the algorithms of the trusted host key types come first and none is dropped`() {
        val plainDefaults: List<String> = defaultNames.filterNot(::isCertificateAlgorithm)
        val certificateDefaults: List<String> = defaultNames.filter(::isCertificateAlgorithm)

        val ed25519First: List<String> = ordered(trust(key("host", ED25519)))
        assertEquals("ssh-ed25519", ed25519First.first())
        assertEquals(defaultNames.sorted(), ed25519First.sorted())
        // Without a trusted CA the certificate algorithms go last.
        assertEquals(certificateDefaults, ed25519First.takeLast(certificateDefaults.size))

        val rsaFirst: List<String> = ordered(trust(key("host", RSA)))
        val rsaAlgorithms: List<String> = plainDefaults.filter {
            KeyUtils.getCanonicalKeyType(it) == "ssh-rsa"
        }
        assertTrue(rsaAlgorithms.containsAll(listOf("rsa-sha2-512", "rsa-sha2-256")))
        assertEquals(rsaAlgorithms, rsaFirst.take(rsaAlgorithms.size))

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

    @Test
    fun `an invalid certificate ends the key exchange unless both settings are configured`() {
        fun abortOnInvalidCertificate(trust: SshTrustedHostMaterial): Boolean {
            val client: SshClient = SshClient.setUpDefaultClient()
            client.trustBastion(trust, bastion)
            return CoreModuleProperties.ABORT_ON_INVALID_CERTIFICATE.getRequired(client)
        }
        assertTrue(abortOnInvalidCertificate(SshTrustedHostMaterial.NONE))
        assertTrue(abortOnInvalidCertificate(trust(host)))
        assertTrue(abortOnInvalidCertificate(caOnly()))
        assertFalse(abortOnInvalidCertificate(trust(host, cas = listOf(ca))))
    }
}
