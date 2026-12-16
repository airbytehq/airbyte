/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.SocketAddress
import java.security.PublicKey
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.NamedFactory
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.session.SessionContext
import org.apache.sshd.common.signature.BuiltinSignatures
import org.apache.sshd.common.signature.Signature
import org.apache.sshd.core.CoreModuleProperties

private val log = KotlinLogging.logger {}

/** What a bastion presented, whether it was accepted, and why; kept for the error mapping. */
internal data class SshHostKeyDecision(
    val accepted: Boolean,
    /** Why the key was accepted or refused, as a clause without a final period. */
    val reason: String,
    /** `<key type> SHA256:<fingerprint>` of the bastion's plain host key. */
    val presentedKey: String,
    /** The same for the CA that signed the presented host certificate, when there was one. */
    val presentedCertificateCa: String?,
)

/**
 * Remembers which host keys of a bastion that is not verified were reported already, so that each
 * one is reported once. One instance belongs to one tunnel: an [SshTunnelManager] shares it between
 * the verifiers of its first connection and of every reconnect.
 */
internal class SshUnverifiedHostKeyWarnings {
    private val reported = LinkedHashSet<String>()

    /**
     * Records that the bastion presented [presentedKey] without being verified.
     *
     * @return null when this key was reported before; otherwise the keys that were reported before
     *   it, which is an empty list the first time.
     */
    @Synchronized
    fun firstReport(presentedKey: String): List<String>? {
        if (presentedKey in reported) return null
        return reported.toList().also { reported.add(presentedKey) }
    }
}

/**
 * Verifies the identity of the SSH bastion against [SshTrustedHostMaterial], that is, against
 * pasted content only.
 * - Nothing configured: every key is accepted, as before, and one warning with the presented key's
 *   fingerprint is logged per [SshUnverifiedHostKeyWarnings], that is, per tunnel: not again when
 *   the library calls the verifier on a key re-exchange, and not again when the tunnel reconnects.
 *   A bastion that later presents another key is reported once more, with that key.
 * - Otherwise the bastion must present a host certificate that passes [certificateProblem], or a
 *   plain key that is one of the trusted host keys.
 *
 * Why not the library's own verifiers (Apache MINA SSHD 2.20.0):
 * - `DHGClient.verifyCertificate` checks a host certificate's type, validity, signature, principals
 *   and critical options, but never that the signing CA is trusted, and it accepts SHA-1 `ssh-rsa`
 *   CA signatures. With `AcceptAllServerKeyVerifier` any self-made CA is therefore accepted. Every
 *   check is repeated here so that none of them depends on the library version or on the key
 *   exchange in use.
 * - `RequiredServerKeyVerifier(key)` also accepts any certificate signed by `key`.
 * - `KnownHostsServerKeyVerifier` only reads a file, and its reader drops the lines it does not
 *   understand.
 *
 * When the library refuses a certificate itself, it ends the key exchange (disconnect code 3)
 * before this verifier is called; [lastDecision] is then still null. See [SshClient.trustBastion]
 * for the one case where that is switched off.
 */
internal class SshHostKeyVerifier(
    private val trust: SshTrustedHostMaterial,
    /**
     * The bastion host exactly as configured and dialled. Host certificate principals are matched
     * against it; there is no DNS lookup in either direction.
     */
    bastionHost: String,
    private val unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
) : ServerKeyVerifier {
    private val bastionHost: String = bastionHost.lowercase()

    val trustedHostKeys: List<String>
        get() = trust.hostKeyDescriptions

    val trustedCaKeys: List<String>
        get() = trust.caKeyDescriptions

    /**
     * The outcome of the latest call. One verifier serves one connection to the bastion, so one
     * field is enough to hand the decision to the error mapping.
     */
    @Volatile
    var lastDecision: SshHostKeyDecision? = null
        private set

    override fun verifyServerKey(
        clientSession: ClientSession?,
        remoteAddress: SocketAddress?,
        serverKey: PublicKey,
    ): Boolean {
        val decision: SshHostKeyDecision =
            try {
                decide(serverKey, clientSession)
            } catch (e: Exception) {
                // Never reached with a healthy library; a failed check must not accept a key.
                log.warn(e) { "The SSH bastion host key could not be checked." }
                SshHostKeyDecision(
                    accepted = trust.isEmpty,
                    reason = "the presented key could not be checked (${e.javaClass.simpleName})",
                    presentedKey = "an unreadable key",
                    presentedCertificateCa = null,
                )
            }
        lastDecision = decision
        if (trust.isEmpty) {
            val reportedBefore: List<String>? =
                unverifiedWarnings.firstReport(decision.presentedKey)
            if (reportedBefore != null) {
                log.warn {
                    "The identity of the SSH bastion is not verified: it presented the host key " +
                        "${decision.presentedKey} and no trusted host key is configured. " +
                        if (reportedBefore.isEmpty()) {
                            ""
                        } else {
                            "This is not the host key it presented before " +
                                "(${reportedBefore.joinToString()}). "
                        } +
                        "Set $TRUSTED_HOST_KEYS_SETTING to pin it."
                }
            }
        } else if (!decision.accepted) {
            log.warn { describeSshHostKeyRefusal(decision, trustedHostKeys, trustedCaKeys) }
        }
        return decision.accepted
    }

    /**
     * Decides on [serverKey], which is an [OpenSshCertificate] when the bastion presented a host
     * certificate that the library did not refuse, and a plain key otherwise.
     */
    internal fun decide(serverKey: PublicKey, session: SessionContext? = null): SshHostKeyDecision {
        val certificate: OpenSshCertificate? = serverKey as? OpenSshCertificate
        val plainKey: PublicKey = certificate?.certPubKey ?: serverKey
        val presentedKey: String = describeSshPublicKey(plainKey)
        val presentedCa: String? = certificate?.caPubKey?.let { describeSshPublicKey(it) }
        fun decision(accepted: Boolean, reason: String) =
            SshHostKeyDecision(accepted, reason, presentedKey, presentedCa)

        if (trust.isEmpty) {
            return decision(true, "no trusted host key and no trusted host CA key is configured")
        }
        var certificateRefusal: String? = null
        if (certificate != null) {
            certificateRefusal =
                certificateProblem(certificate, session)
                    ?: return decision(true, "it is a valid host certificate from a trusted CA")
        }
        // As OpenSSH does, a host certificate that is not acceptable counts as its plain key. This
        // is the only way a key is accepted without a certificate: it has to be a trusted host
        // key, and a certificate nested in a certificate is not a plain key.
        if (plainKey !is OpenSshCertificate && isOneOf(plainKey, trust.hostKeys)) {
            return decision(true, "it is one of the trusted host keys")
        }
        return decision(
            false,
            when {
                certificateRefusal != null && trust.hostKeys.isEmpty() -> certificateRefusal
                certificateRefusal != null ->
                    "$certificateRefusal, and its host key is not one of the trusted host keys"
                trust.hostKeys.isEmpty() ->
                    "the bastion presented a plain host key, not a host certificate, and only " +
                        "trusted host CA keys are configured"
                else -> "the host key is not one of the trusted host keys"
            },
        )
    }

    /**
     * Returns why [certificate] is not acceptable, or null when it is. Each of these checks is
     * needed for "signed by a trusted CA" to mean anything:
     * - the signing CA key is a plain key and one of the trusted host CA keys;
     * - the CA signature algorithm is in [ALLOWED_CA_SIGNATURE_ALGORITHMS] and fits the CA key;
     * - it is a host certificate, not a user certificate;
     * - it is valid now;
     * - the CA signature verifies;
     * - one of its principals matches the configured bastion host (empty principals are refused);
     * - it has no critical options (none is defined for host certificates).
     */
    private fun certificateProblem(
        certificate: OpenSshCertificate,
        session: SessionContext?,
    ): String? {
        val caKey: PublicKey? = certificate.caPubKey
        if (caKey == null || caKey is OpenSshCertificate) {
            return "the host certificate is signed by a certificate, not by a CA key"
        }
        if (trust.caKeys.isEmpty()) {
            return "the bastion presented a host certificate and no trusted host CA key is " +
                "configured"
        }
        if (!isOneOf(caKey, trust.caKeys)) {
            return "the host certificate is signed by a CA that is not one of the trusted host " +
                "CA keys"
        }
        val algorithm: String? = certificate.signatureAlgorithm
        if (algorithm == null || algorithm !in ALLOWED_CA_SIGNATURE_ALGORITHMS) {
            // The name is read from the signature before anything is verified: it is whatever the
            // server sent, and only the one name worth explaining is repeated.
            val named: String =
                if (algorithm == SHA1_RSA_SIGNATURE_ALGORITHM) {
                    "the SHA-1 algorithm $SHA1_RSA_SIGNATURE_ALGORITHM, which is not allowed"
                } else {
                    "an algorithm that is not allowed"
                }
            return "the host certificate is signed with $named (allowed: " +
                "${ALLOWED_CA_SIGNATURE_ALGORITHMS.joinToString()})"
        }
        if (KeyUtils.getCanonicalKeyType(algorithm) != KeyUtils.getKeyType(caKey)) {
            return "the host certificate's signature algorithm $algorithm does not fit its CA key"
        }
        if (certificate.type != OpenSshCertificate.Type.HOST) {
            return "the certificate is a user certificate, not a host certificate"
        }
        if (!OpenSshCertificate.isValidNow(certificate)) {
            return "the host certificate is expired or not valid yet"
        }
        if (!signatureVerifies(certificate, caKey, algorithm, session)) {
            return "the CA signature of the host certificate does not verify"
        }
        val principals: List<String> = certificate.principals.orEmpty().filter { it.isNotEmpty() }
        if (principals.isEmpty()) {
            return "the host certificate names no principal"
        }
        if (principals.none { principalMatches(it, bastionHost) }) {
            return "the host certificate is for $principals, not for $bastionHost"
        }
        if (!certificate.criticalOptions.isNullOrEmpty()) {
            return "the host certificate has critical options, which are not supported: " +
                certificate.criticalOptions.map { it.name }
        }
        return null
    }

    private fun signatureVerifies(
        certificate: OpenSshCertificate,
        caKey: PublicKey,
        algorithm: String,
        session: SessionContext?,
    ): Boolean =
        try {
            // Resolved from the built-in algorithms by the name in the signature, which was
            // checked against the allowed list, and not from the session's negotiable list.
            val verifier: Signature? =
                BuiltinSignatures.fromFactoryName(algorithm)?.takeIf { it.isSupported }?.create()
            verifier != null &&
                run {
                    verifier.initVerifier(session, caKey)
                    verifier.update(session, certificate.message)
                    verifier.verify(session, certificate.signature)
                }
        } catch (e: Exception) {
            log.warn(e) { "The CA signature of the SSH host certificate could not be checked." }
            false
        }

    private fun isOneOf(key: PublicKey, trusted: List<PublicKey>): Boolean = trusted.any {
        KeyUtils.compareKeys(it, key)
    }

    companion object {
        /**
         * Mirrors the default `CASignatureAlgorithms` of OpenSSH: SHA-1 `ssh-rsa` signatures are
         * not accepted from a certificate authority.
         */
        val ALLOWED_CA_SIGNATURE_ALGORITHMS: Set<String> =
            setOf(
                "ssh-ed25519",
                "ecdsa-sha2-nistp256",
                "ecdsa-sha2-nistp384",
                "ecdsa-sha2-nistp521",
                "rsa-sha2-512",
                "rsa-sha2-256",
            )

        private const val SHA1_RSA_SIGNATURE_ALGORITHM = "ssh-rsa"

        /**
         * OpenSSH matches the principals of a host certificate as patterns: `*` stands for any run
         * of characters, `?` for exactly one. [host] is expected in lower case, as OpenSSH
         * lower-cases the host name before matching.
         */
        fun principalMatches(principal: String, host: String): Boolean {
            val pattern: String =
                principal.toList().joinToString("") {
                    when (it) {
                        '*' -> ".*"
                        '?' -> "."
                        else -> Regex.escape(it.toString())
                    }
                }
            return Regex(pattern).matches(host)
        }
    }
}

/**
 * One sentence naming what the bastion presented, why it was refused and what was expected, with
 * key types and SHA256 fingerprints.
 */
internal fun describeSshHostKeyRefusal(
    decision: SshHostKeyDecision,
    trustedHostKeys: List<String>,
    trustedCaKeys: List<String>,
): String {
    val presented: String =
        if (decision.presentedCertificateCa == null) {
            "the host key ${decision.presentedKey}"
        } else {
            "a host certificate for the host key ${decision.presentedKey}, signed by the CA " +
                decision.presentedCertificateCa
        }
    return "The SSH bastion is not trusted: ${decision.reason}. It presented $presented. " +
        describeSshExpectedKeys(trustedHostKeys, trustedCaKeys)
}

/** "Expected ..." sentence listing the configured keys with their settings. */
internal fun describeSshExpectedKeys(
    trustedHostKeys: List<String>,
    trustedCaKeys: List<String>,
): String {
    val expected: List<String> =
        listOfNotNull(
            trustedHostKeys
                .takeIf { it.isNotEmpty() }
                ?.let { "one of the $TRUSTED_HOST_KEYS_SETTING (${it.joinToString()})" },
            trustedCaKeys
                .takeIf { it.isNotEmpty() }
                ?.let {
                    "a host certificate signed by one of the $TRUSTED_HOST_CA_KEYS_SETTING " +
                        "(${it.joinToString()})"
                },
        )
    return if (expected.isEmpty()) {
        "Neither $TRUSTED_HOST_KEYS_SETTING nor $TRUSTED_HOST_CA_KEYS_SETTING is configured."
    } else {
        "Expected ${expected.joinToString(" or ")}."
    }
}

/**
 * Host key algorithm preference of the client for [trust], given the library [defaults].
 * - Nothing configured: unchanged.
 * - Trusted host CA keys are configured: the certificate algorithms stay first, so a bastion that
 *   has a host certificate presents it.
 * - Only trusted host keys are configured: the certificate algorithms go last. No certificate can
 *   be accepted as one, and asking for it first would let the library refuse it (for its
 *   principals, for example) before the trusted plain key is ever looked at.
 * - The algorithms of the trusted host key types come before the other plain algorithms. A bastion
 *   has one host key per key type and presents the one for the first algorithm of the client that
 *   it supports; without this a bastion with several host keys may never present the trusted one.
 *
 * The list is reordered, never shortened: a bastion that only has a key of another type still
 * presents it, so the error can show its fingerprint instead of a failed negotiation. The same list
 * also decides how the client signs when it logs in with a private key; the algorithms of one key
 * type keep their relative order, so that is not affected.
 */
internal fun orderSshHostKeyAlgorithms(
    trust: SshTrustedHostMaterial,
    defaults: List<NamedFactory<Signature>>,
): List<NamedFactory<Signature>> {
    if (trust.isEmpty) return defaults
    val trustedTypes: Set<String> = trust.hostKeys.map { KeyUtils.getKeyType(it) }.toSet()
    val (certificateAlgorithms, plainAlgorithms) =
        defaults.partition { KeyUtils.isCertificateAlgorithm(it.name) }
    val (trusted, others) =
        plainAlgorithms.partition { KeyUtils.getCanonicalKeyType(it.name) in trustedTypes }
    return if (trust.caKeys.isNotEmpty()) {
        certificateAlgorithms + trusted + others
    } else {
        trusted + others + certificateAlgorithms
    }
}

/**
 * Installs an [SshHostKeyVerifier] for [trust] and the matching host key algorithm preference. Call
 * before [SshClient.start].
 */
internal fun SshClient.trustBastion(
    trust: SshTrustedHostMaterial,
    bastionHost: String,
    unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
): SshHostKeyVerifier {
    val verifier = SshHostKeyVerifier(trust, bastionHost, unverifiedWarnings)
    serverKeyVerifier = verifier
    signatureFactories = orderSshHostKeyAlgorithms(trust, signatureFactories)
    if (trust.caKeys.isNotEmpty() && trust.hostKeys.isNotEmpty()) {
        // Both a CA and plain keys are trusted. As OpenSSH does, a host certificate that is not
        // acceptable must then count as its plain key, which may be a trusted host key. By default
        // the library ends the key exchange when its own certificate check fails, and the verifier
        // is never asked. With this property off it hands the certified plain key to the verifier
        // instead, which accepts a plain key only when it is one of the trusted host keys; the
        // verifier cannot tell that a certificate was presented, and does not need to.
        //
        // The property stays on in every other case. With nothing configured the library check is
        // the only one there is. With a CA only, a refused certificate can never be accepted, and
        // the library's reason is the better error.
        CoreModuleProperties.ABORT_ON_INVALID_CERTIFICATE[this] = false
    }
    return verifier
}
