/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.InetAddress
import java.net.SocketAddress
import java.security.PublicKey
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.kex.DHGClient
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.NamedFactory
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.kex.BuiltinDHFactories
import org.apache.sshd.common.kex.DHFactory
import org.apache.sshd.common.kex.KeyExchange
import org.apache.sshd.common.kex.KeyExchangeFactory
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionContext
import org.apache.sshd.common.signature.BuiltinSignatures
import org.apache.sshd.common.signature.Signature
import org.apache.sshd.common.util.net.SshdSocketAddress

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
    /**
     * True when the key was refused because the presented host certificate is not valid in itself,
     * whoever signed it: [reason] is then one of the fixed clauses of [invalidCertificateReason].
     */
    val invalidCertificate: Boolean = false,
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
 * pasted content only. It is the one place where a host certificate is checked, in every mode: the
 * library's own check does not run, see [certificateBlindKeyExchanges].
 * - A host certificate must be valid in itself, whatever is configured: see
 *   [invalidCertificateReason]. One that is not is refused, except that with trusted host keys it
 *   counts as its plain key, as in OpenSSH.
 * - Nothing configured: every plain key and every valid host certificate is accepted, as before,
 *   and one warning with the presented key's fingerprint is logged per
 *   [SshUnverifiedHostKeyWarnings], that is, per tunnel: not again when the library calls the
 *   verifier on a key re-exchange, and not again when the tunnel reconnects. A bastion that later
 *   presents another key is reported once more, with that key.
 * - Otherwise the bastion must present a valid host certificate that passes [untrustedReason], or a
 *   plain key that is one of the trusted host keys.
 *
 * Why not the library's own verifiers (Apache MINA SSHD 2.20.0):
 * - `DHGClient.verifyCertificate` checks a host certificate's type, validity, signature, principals
 *   and critical options, but never that the signing CA is trusted, and it accepts SHA-1 `ssh-rsa`
 *   CA signatures. With `AcceptAllServerKeyVerifier` any self-made CA is therefore accepted. Every
 *   check is made here, in every mode, so that one place decides and none of them depends on the
 *   library version or on the key exchange in use.
 * - `RequiredServerKeyVerifier(key)` also accepts any certificate signed by `key`.
 * - `KnownHostsServerKeyVerifier` only reads a file, and its reader drops the lines it does not
 *   understand.
 */
internal class SshHostKeyVerifier(
    private val trust: SshTrustedHostMaterial,
    /**
     * The bastion host exactly as configured and dialled. Host certificate principals are matched
     * against it; there is no DNS lookup in either direction.
     */
    bastionHost: String,
    private val unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
    /** What the warnings go through; the library calls the verifier while a connection is made. */
    private val logLines: SshHeldLog = SshHeldLog.NONE,
) : ServerKeyVerifier {
    private val bastionHost: String = bastionHost.lowercase()

    /**
     * The names that a principal may match: the host as configured, and for an IP address also its
     * canonical form, which is the one the library compared with (`::1` is `0:0:0:0:0:0:0:1`).
     */
    private val bastionHostForms: Set<String> = setOfNotNull(this.bastionHost, canonicalIp())

    private fun canonicalIp(): String? =
        if (
            SshdSocketAddress.isIPv4Address(bastionHost) ||
                SshdSocketAddress.isIPv6Address(bastionHost)
        ) {
            // An address literal is parsed, not looked up.
            runCatching { InetAddress.getByName(bastionHost).hostAddress.lowercase() }.getOrNull()
        } else {
            null
        }

    /** True when neither trust setting is configured. */
    val trustIsEmpty: Boolean
        get() = trust.isEmpty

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
                logLines.log { log.warn(e) { "The SSH bastion host key could not be checked." } }
                SshHostKeyDecision(
                    // Without a trust setting a plain key needs no check, and is accepted as ever.
                    accepted = trust.isEmpty && serverKey !is OpenSshCertificate,
                    reason = "the presented key could not be checked (${e.javaClass.simpleName})",
                    presentedKey = "an unreadable key",
                    presentedCertificateCa = null,
                )
            }
        lastDecision = decision
        if (trust.isEmpty && decision.accepted) {
            val reportedBefore: List<String>? =
                unverifiedWarnings.firstReport(decision.presentedKey)
            if (reportedBefore != null) {
                logLines.log {
                    log.warn {
                        "The identity of the SSH bastion is not verified: it presented the host " +
                            "key ${decision.presentedKey} and no trusted host key is configured. " +
                            if (reportedBefore.isEmpty()) {
                                ""
                            } else {
                                "This is not the host key it presented before " +
                                    "(${reportedBefore.joinToString()}). "
                            } +
                            "Set $TRUSTED_HOST_KEYS_SETTING to pin it."
                    }
                }
            }
        } else if (!decision.accepted) {
            logLines.log {
                log.warn { describeSshHostKeyRefusal(decision, trustedHostKeys, trustedCaKeys) }
            }
        }
        return decision.accepted
    }

    /**
     * Decides on [serverKey], which is an [OpenSshCertificate] when the bastion presented a host
     * certificate, and a plain key otherwise.
     */
    internal fun decide(serverKey: PublicKey, session: SessionContext? = null): SshHostKeyDecision {
        val certificate: OpenSshCertificate? = serverKey as? OpenSshCertificate
        val plainKey: PublicKey = certificate?.certPubKey ?: serverKey
        val presentedKey: String = describeSshPublicKey(plainKey)
        val presentedCa: String? =
            certificate
                ?.caPubKey
                ?.takeIf { it !is OpenSshCertificate }
                ?.let { describeSshPublicKey(it) }
        fun decision(accepted: Boolean, reason: String, invalidCertificate: Boolean = false) =
            SshHostKeyDecision(accepted, reason, presentedKey, presentedCa, invalidCertificate)

        val invalid: String? = certificate?.let { invalidCertificateReason(it, session) }
        if (trust.isEmpty) {
            return if (invalid == null) {
                decision(true, "no trusted host key and no trusted host CA key is configured")
            } else {
                decision(false, invalid, invalidCertificate = true)
            }
        }
        var untrusted: String? = null
        if (certificate != null && invalid == null) {
            untrusted =
                untrustedReason(certificate)
                    ?: return decision(true, "it is a valid host certificate from a trusted CA")
        }
        // As OpenSSH does, a host certificate that is not acceptable counts as its plain key. This
        // is the only way a key is accepted without a certificate: it has to be a trusted host
        // key, and a certificate nested in a certificate is not a plain key.
        if (plainKey !is OpenSshCertificate && isOneOf(plainKey, trust.hostKeys)) {
            return decision(true, "it is one of the trusted host keys")
        }
        return when {
            invalid != null && trust.hostKeys.isEmpty() ->
                decision(false, invalid, invalidCertificate = true)
            invalid != null ->
                decision(
                    false,
                    "the host certificate was refused ($invalid), and its host key is not one " +
                        "of the trusted host keys",
                )
            untrusted != null && trust.hostKeys.isEmpty() -> decision(false, untrusted)
            untrusted != null ->
                decision(
                    false,
                    "$untrusted, and its host key is not one of the trusted host keys",
                )
            trust.hostKeys.isEmpty() ->
                decision(
                    false,
                    "the bastion presented a plain host key, not a host certificate, and only " +
                        "trusted host CA keys are configured",
                )
            else -> decision(false, "the host key is not one of the trusted host keys")
        }
    }

    /**
     * Returns why [certificate] is not valid in itself, or null when it is. These are the checks of
     * the library's own certificate check, in its order, and they apply whatever is configured:
     * - it is signed by a CA key, not by another certificate;
     * - it is a host certificate, not a user certificate;
     * - it is valid now;
     * - the CA signature algorithm fits the CA key, and the CA signature verifies;
     * - one of its principals matches the configured bastion host (empty principals are refused);
     * - it has no critical options (none is defined for host certificates).
     *
     * The clauses are fixed wording. The key ID, the principals and the options of a certificate
     * are whatever the server chose to send, mostly read before any signature is verified: they are
     * not repeated in a message that tells the user which setting to change.
     */
    private fun invalidCertificateReason(
        certificate: OpenSshCertificate,
        session: SessionContext?,
    ): String? {
        val caKey: PublicKey? = certificate.caPubKey
        if (caKey == null || caKey is OpenSshCertificate) {
            return "it is signed by a certificate, not by a CA key"
        }
        if (certificate.type != OpenSshCertificate.Type.HOST) {
            return "it is a user certificate, not a host certificate"
        }
        if (!OpenSshCertificate.isValidNow(certificate)) {
            return "it is expired or not valid yet"
        }
        val algorithm: String? = certificate.signatureAlgorithm
        if (
            algorithm == null ||
                KeyUtils.getCanonicalKeyType(algorithm) != KeyUtils.getKeyType(caKey)
        ) {
            return "its signature algorithm does not fit its CA key"
        }
        if (!signatureVerifies(certificate, caKey, algorithm, session)) {
            return "its CA signature does not verify"
        }
        val principals: List<String> = certificate.principals.orEmpty().filter { it.isNotEmpty() }
        if (principals.isEmpty()) {
            return "it names no principal"
        }
        if (
            principals.none { principal ->
                bastionHostForms.any { principalMatches(principal, it) }
            }
        ) {
            return "none of its principals matches the configured tunnel host"
        }
        if (!certificate.criticalOptions.isNullOrEmpty()) {
            return "it has critical options, which are not supported"
        }
        return null
    }

    /**
     * Returns why a valid [certificate] does not identify a trusted bastion, or null when it does:
     * - the signing CA key is one of the trusted host CA keys;
     * - the CA signature algorithm is in [ALLOWED_CA_SIGNATURE_ALGORITHMS].
     */
    private fun untrustedReason(certificate: OpenSshCertificate): String? {
        if (trust.caKeys.isEmpty()) {
            return "the bastion presented a host certificate and no trusted host CA key is " +
                "configured"
        }
        if (!isOneOf(certificate.caPubKey, trust.caKeys)) {
            return "the host certificate is signed by a CA that is not one of the trusted host " +
                "CA keys"
        }
        val algorithm: String = certificate.signatureAlgorithm
        if (algorithm !in ALLOWED_CA_SIGNATURE_ALGORITHMS) {
            // The signature verified, so the name is one that the library knows; only the one
            // worth explaining is repeated.
            val named: String =
                if (algorithm == SHA1_RSA_SIGNATURE_ALGORITHM) {
                    "the SHA-1 algorithm $SHA1_RSA_SIGNATURE_ALGORITHM, which is not allowed"
                } else {
                    "an algorithm that is not allowed"
                }
            return "the host certificate is signed with $named (allowed: " +
                "${ALLOWED_CA_SIGNATURE_ALGORITHMS.joinToString()})"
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
            // Resolved from the built-in algorithms by the name in the signature, and not from
            // the session's negotiable list.
            val verifier: Signature? =
                BuiltinSignatures.fromFactoryName(algorithm)?.takeIf { it.isSupported }?.create()
            verifier != null &&
                run {
                    verifier.initVerifier(session, caKey)
                    verifier.update(session, certificate.message)
                    verifier.verify(session, certificate.signature)
                }
        } catch (e: Exception) {
            logLines.log {
                log.warn(e) { "The CA signature of the SSH host certificate could not be checked." }
            }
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
         *
         * The principal is whatever the server sent. It is matched in place, in at most
         * `principal.length * host.length` steps, that is, in time linear in its length.
         */
        fun principalMatches(principal: String, host: String): Boolean {
            var p = 0
            var h = 0
            // Where the latest `*` is, and how much of the host it has taken so far.
            var star = -1
            var taken = 0
            while (h < host.length) {
                when {
                    // Before the literal comparison: a `*` is a wildcard whatever the host has.
                    p < principal.length && principal[p] == '*' -> {
                        star = p++
                        taken = h
                    }
                    p < principal.length && (principal[p] == '?' || principal[p] == host[h]) -> {
                        p++
                        h++
                    }
                    star >= 0 -> {
                        // The latest `*` takes one more character; nothing before it is redone.
                        p = star + 1
                        h = ++taken
                    }
                    else -> return false
                }
            }
            while (p < principal.length && principal[p] == '*') p++
            return p == principal.length
        }
    }
}

/**
 * What the user is told about a refused bastion: what it presented, why it was refused and what was
 * expected, with key types and SHA256 fingerprints.
 */
internal fun describeSshHostKeyRefusal(
    decision: SshHostKeyDecision,
    trustedHostKeys: List<String>,
    trustedCaKeys: List<String>,
): String {
    if (decision.invalidCertificate) {
        return describeSshInvalidCertificate(decision.reason, trustedHostKeys, trustedCaKeys)
    }
    val presented: String =
        if (decision.presentedCertificateCa == null) {
            "the host key ${decision.presentedKey}"
        } else {
            "a host certificate for the host key ${decision.presentedKey}, signed by the CA " +
                decision.presentedCertificateCa
        }
    return "The SSH bastion is not trusted: ${decision.reason}. It presented $presented. " +
        describeSshExpectedKeys(trustedHostKeys, trustedCaKeys) +
        " " +
        SSH_UNEXPECTED_HOST_KEY_ADVICE
}

/** Ends every "not trusted" message. */
internal const val SSH_UNEXPECTED_HOST_KEY_ADVICE: String =
    "An unexpected host key can mean that the connection is intercepted: confirm the new key " +
        "with the administrator of the bastion before trusting it."

/**
 * What the user is told about a host certificate that is not valid in itself; [reason] is a clause
 * of fixed wording.
 */
internal fun describeSshInvalidCertificate(
    reason: String,
    trustedHostKeys: List<String>,
    trustedCaKeys: List<String>,
): String =
    "The SSH bastion presented a host certificate that was refused: $reason. " +
        describeSshExpectedKeys(trustedHostKeys, trustedCaKeys) +
        if (trustedHostKeys.isEmpty()) {
            " To verify the bastion by its plain host key instead, set $TRUSTED_HOST_KEYS_SETTING."
        } else {
            ""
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
 * The host key algorithms that the client offers for [trust], in its order of preference, given the
 * library [defaults].
 * - Nothing configured: unchanged.
 * - Trusted host CA keys are configured: the certificate algorithms stay first, so a bastion that
 *   has a host certificate presents it.
 * - Only trusted host keys are configured: the certificate algorithms are not offered. No
 *   certificate can be accepted as one, and a host that has a certificate can always sign with its
 *   plain key, so nothing a certificate carries has to be read at all.
 * - The algorithms of the trusted host key types come before the other plain algorithms. A bastion
 *   has one host key per key type and presents the one for the first algorithm of the client that
 *   it supports; without this a bastion with several host keys may never present the trusted one.
 *
 * The plain algorithms are reordered, never dropped: a bastion that only has a key of another type
 * still presents it, so the error can show its fingerprint instead of a failed negotiation. The
 * same list also decides how the client signs when it logs in with a private key; the algorithms of
 * one key type keep their relative order, so that is not affected.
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
        trusted + others
    }
}

/**
 * The key exchanges of the client, as the library sets them up ([defaults]: same names, same
 * order), without the library's own check of a host certificate. [SshHostKeyVerifier] makes every
 * one of its checks, and more, in every mode, so that one place decides.
 *
 * `DHGClient.verifyCertificate` is the one method that is replaced, by an override: when a library
 * upgrade renames it or changes its parameters, this file stops compiling. The group exchange
 * (`DHGEXClient`) has no such check and is kept as it is.
 */
internal fun certificateBlindKeyExchanges(
    defaults: List<KeyExchangeFactory>,
): List<KeyExchangeFactory> = defaults.map { default ->
    val dh: BuiltinDHFactories? = BuiltinDHFactories.fromFactoryName(default.name)
    if (dh == null || dh.isGroupExchange) default else CertificateBlindKeyExchangeFactory(dh)
}

/** Creates a [CertificateBlindDhgClient] under the name of the library's key exchange. */
internal class CertificateBlindKeyExchangeFactory(private val dh: DHFactory) : KeyExchangeFactory {
    override fun getName(): String = dh.name

    override fun createKeyExchange(session: Session): KeyExchange =
        CertificateBlindDhgClient(dh, session)

    override fun toString(): String = "CertificateBlindKeyExchangeFactory[$name]"
}

private class CertificateBlindDhgClient(dh: DHFactory, session: Session) : DHGClient(dh, session) {
    /** Checks nothing: the server key verifier of the session checks the certificate. */
    override fun verifyCertificate(session: Session, openSshKey: OpenSshCertificate) = Unit
}

/**
 * Installs an [SshHostKeyVerifier] for [trust], the matching host key algorithms, and key exchanges
 * that leave the check of a host certificate to the verifier. Call before [SshClient.start].
 */
internal fun SshClient.trustBastion(
    trust: SshTrustedHostMaterial,
    bastionHost: String,
    unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
    logLines: SshHeldLog = SshHeldLog.NONE,
): SshHostKeyVerifier {
    val verifier = SshHostKeyVerifier(trust, bastionHost, unverifiedWarnings, logLines)
    serverKeyVerifier = verifier
    signatureFactories = orderSshHostKeyAlgorithms(trust, signatureFactories)
    keyExchangeFactories = certificateBlindKeyExchanges(keyExchangeFactories)
    return verifier
}
