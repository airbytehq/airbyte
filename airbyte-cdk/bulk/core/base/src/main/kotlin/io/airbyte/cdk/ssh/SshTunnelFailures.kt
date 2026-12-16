/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.SshException

/**
 * Classifies an [SshException] raised while a tunnel session was being opened.
 *
 * Mistakes in the configuration become a [ConfigErrorException]:
 * - a timeout, as before;
 * - the bastion's host key or host certificate was refused by the [SshHostKeyVerifier]. The library
 *   reports that as "Server key did not validate" with disconnect code 9, from
 *   `session.auth().verify(...)`, because the key exchange only starts after `connect` returned;
 * - the library refused the bastion's host certificate itself, see [certificateRefusedByLibrary];
 * - the bastion refused the login: wrong user, key or password, or an authentication method that
 *   the bastion does not allow. All of them are the same "No more authentication methods available"
 *   to the client.
 *
 * Everything else is wrapped in a [RuntimeException], as before. That includes network failures:
 * connection refused, unknown host, a connection that is reset.
 */
internal fun mapSshTunnelFailure(
    e: SshException,
    verifier: SshHostKeyVerifier,
    user: String,
    authentication: String,
): RuntimeException {
    val message: String = e.message.orEmpty()
    if (message.lowercase().contains("failed to get operation result within specified timeout")) {
        return ConfigErrorException(SSH_TIMEOUT_DISPLAY_MESSAGE, e)
    }
    val decision: SshHostKeyDecision? = verifier.lastDecision
    if (decision != null && !decision.accepted) {
        return ConfigErrorException(
            describeSshHostKeyRefusal(decision, verifier.trustedHostKeys, verifier.trustedCaKeys),
            e,
        )
    }
    val libraryRefusal: String? = if (decision == null) certificateRefusedByLibrary(e) else null
    if (libraryRefusal != null) {
        return ConfigErrorException(
            "The SSH bastion presented a host certificate that was refused: $libraryRefusal. " +
                describeSshExpectedKeys(verifier.trustedHostKeys, verifier.trustedCaKeys) +
                if (verifier.trustedHostKeys.isEmpty()) {
                    " To verify the bastion by its plain host key instead, set " +
                        "$TRUSTED_HOST_KEYS_SETTING."
                } else {
                    ""
                },
            e,
        )
    }
    if (e.disconnectCode == SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE) {
        return ConfigErrorException(
            "The SSH bastion refused the login of user '$user' with the configured " +
                "$authentication. Check the user name and the $authentication, and that the " +
                "bastion allows this kind of authentication.",
            e,
        )
    }
    return RuntimeException(e)
}

/**
 * Whether a failed attempt to connect to the bastion is worth repeating when a lost tunnel is
 * re-established. [failure] is what [SshTunnelConnector.connect] threw.
 * - Network failures are: the bastion that restarts refuses connections, or does not answer, for a
 *   while. A timeout is one of them, although [mapSshTunnelFailure] makes it a config error for the
 *   first connection, where a wrong host or port is the likely reason.
 * - The other config errors are not: a host key that is not trusted and a login that is refused
 *   stay that way, and repeating a refused login can lock the account.
 */
internal fun isTransientSshTunnelFailure(failure: Throwable): Boolean =
    failure !is ConfigErrorException || failure.message == SSH_TIMEOUT_DISPLAY_MESSAGE

/**
 * Returns why the library refused the bastion's host certificate, or null when [e] is something
 * else. `DHGClient.verifyCertificate` ends the key exchange with disconnect code 3 before the
 * server key verifier is called when it finds the certificate invalid. Other key exchange failures
 * share the code, so the fixed beginnings of its messages tell them apart.
 *
 * The reason is given in words of our own, not in the library's. Its messages quote the
 * certificate's key ID, principals and options, and most of its checks run before the CA signature
 * is verified, on a CA that nobody trusts anyway: that text is whatever the server chose to send,
 * and it does not belong in a message that tells the user which setting to change. The library's
 * message stays available in the cause.
 */
private fun certificateRefusedByLibrary(e: SshException): String? {
    if (e.disconnectCode != SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED) return null
    val message: String = e.message.orEmpty()
    return LIBRARY_CERTIFICATE_REFUSALS.firstOrNull { message.startsWith(it.first) }?.second
}

private const val LIBRARY_CHECK_FAILED = "KeyExchange signature verification failed"

/** Fixed beginnings of the messages of `DHGClient.verifyCertificate`, and what they mean. */
private val LIBRARY_CERTIFICATE_REFUSALS: List<Pair<String, String>> =
    listOf(
        "$LIBRARY_CHECK_FAILED, not a host key" to
            "it is a user certificate, not a host certificate",
        "$LIBRARY_CHECK_FAILED, CA expired" to "it is expired or not valid yet",
        "Found invalid signature alg" to "its signature algorithm does not fit its CA key",
        "KeyExchange CA signature verification failed" to "its CA signature does not verify",
        "$LIBRARY_CHECK_FAILED, invalid principal" to
            "none of its principals matches the configured tunnel host",
        "$LIBRARY_CHECK_FAILED, could not determine connect host" to
            "its principals could not be matched against the tunnel host",
        "$LIBRARY_CHECK_FAILED because the certificate has no principals" to
            "it names no principal",
        "$LIBRARY_CHECK_FAILED, unrecognized critical options" to
            "it has critical options, which are not supported",
    )
