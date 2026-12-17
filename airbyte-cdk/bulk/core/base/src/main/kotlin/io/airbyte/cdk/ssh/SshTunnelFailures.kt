/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import java.io.InterruptedIOException
import java.util.concurrent.TimeoutException
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.SshException

/** What went wrong in one attempt to connect to the bastion; decides whether it is repeated. */
internal enum class SshTunnelFailureKind {
    /** The bastion did not answer in time. */
    TIMEOUT,

    /** The bastion's host key or host certificate is not trusted. Does not heal by itself. */
    HOST_KEY_REFUSED,

    /** The bastion refused the user, the key or the password. */
    LOGIN_REFUSED,

    /** The forwarder could not listen on the local port it was asked for: something else does. */
    LOCAL_PORT_IN_USE,

    /** Everything else: connection refused, unknown host, a connection that is reset. */
    NETWORK,
}

/**
 * One failed attempt of [SshTunnelConnector.connect], classified.
 *
 * The classification is carried here, never read back from a message: [failure] is what the first
 * connection of a tunnel throws to its caller, and [reason] says the same in a few words that are
 * true of any attempt, a reconnect included, without advice about the configuration.
 */
internal class SshTunnelAttemptFailure(
    val kind: SshTunnelFailureKind,
    val failure: Throwable,
    val reason: String,
) : RuntimeException(reason, failure)

/**
 * Classifies an [SshException] raised while a tunnel session was being opened.
 *
 * For the first connection of a tunnel, mistakes in the configuration become a
 * [ConfigErrorException]:
 * - a timeout, as before;
 * - the bastion's host key or host certificate was refused by the [SshHostKeyVerifier]. The library
 *   reports that as "Server key did not validate" with disconnect code 9, from
 *   `session.auth().verify(...)`, because the key exchange only starts after `connect` returned;
 * - the library refused the bastion's host certificate itself, see [certificateRefusedByLibrary].
 *   The key exchanges of the client leave that check to the verifier, see
 *   [certificateBlindKeyExchanges], so this is a second line only;
 * - with a trust setting, the bastion did not prove that it holds the host key it presented, see
 *   [hostKeyNotProven];
 * - the bastion refused the login: wrong user, key or password, or an authentication method that
 *   the bastion does not allow. All of them are the same "No more authentication methods available"
 *   to the client.
 *
 * Everything else is wrapped in a [RuntimeException], as before. That includes network failures:
 * connection refused, unknown host, a connection that is reset.
 */
internal fun classifySshTunnelFailure(
    e: SshException,
    verifier: SshHostKeyVerifier,
    user: String,
    authentication: String,
): SshTunnelAttemptFailure {
    val message: String = e.message.orEmpty()
    if (isTimeout(e)) {
        return SshTunnelAttemptFailure(
            SshTunnelFailureKind.TIMEOUT,
            ConfigErrorException(SSH_TIMEOUT_DISPLAY_MESSAGE, e),
            "the bastion did not answer in time",
        )
    }
    val decision: SshHostKeyDecision? = verifier.lastDecision
    if (decision != null && !decision.accepted) {
        val refusal: String =
            describeSshHostKeyRefusal(decision, verifier.trustedHostKeys, verifier.trustedCaKeys)
        return SshTunnelAttemptFailure(
            SshTunnelFailureKind.HOST_KEY_REFUSED,
            ConfigErrorException(refusal, e),
            refusal,
        )
    }
    val libraryRefusal: String? = if (decision == null) certificateRefusedByLibrary(e) else null
    if (libraryRefusal != null) {
        val refusal: String =
            describeSshInvalidCertificate(
                libraryRefusal,
                verifier.trustedHostKeys,
                verifier.trustedCaKeys,
            )
        return SshTunnelAttemptFailure(
            SshTunnelFailureKind.HOST_KEY_REFUSED,
            ConfigErrorException(refusal, e),
            refusal,
        )
    }
    if (decision == null && !verifier.trustIsEmpty && hostKeyNotProven(e)) {
        val refusal: String =
            "The SSH bastion could not prove that it holds the host key that it presented: " +
                "its signature of the key exchange does not verify. " +
                describeSshExpectedKeys(verifier.trustedHostKeys, verifier.trustedCaKeys) +
                " " +
                SSH_UNEXPECTED_HOST_KEY_ADVICE
        return SshTunnelAttemptFailure(
            SshTunnelFailureKind.HOST_KEY_REFUSED,
            ConfigErrorException(refusal, e),
            refusal,
        )
    }
    if (e.disconnectCode == SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE) {
        return SshTunnelAttemptFailure(
            SshTunnelFailureKind.LOGIN_REFUSED,
            ConfigErrorException(
                "The SSH bastion refused the login of user '$user' with the configured " +
                    "$authentication. Check the user name and the $authentication, and that the " +
                    "bastion allows this kind of authentication.",
                e,
            ),
            "the bastion refused the login of user '$user' with the configured $authentication",
        )
    }
    return SshTunnelAttemptFailure(
        SshTunnelFailureKind.NETWORK,
        RuntimeException(e),
        describeRootCause(e),
    )
}

/** What the first connection of a tunnel throws for [e]; see [classifySshTunnelFailure]. */
internal fun mapSshTunnelFailure(
    e: SshException,
    verifier: SshHostKeyVerifier,
    user: String,
    authentication: String,
): RuntimeException =
    classifySshTunnelFailure(e, verifier, user, authentication).failure as RuntimeException

/**
 * True when a wait for the bastion ran out. The library raises an [SshException] whose cause is a
 * [TimeoutException]; the wording of its message, which was all that was looked at before, still
 * counts.
 */
private fun isTimeout(e: SshException): Boolean =
    e.cause is TimeoutException ||
        e.message
            .orEmpty()
            .lowercase()
            .contains("failed to get operation result within specified timeout")

/** True when [e] says that the thread was interrupted: the failure of that thread alone. */
internal fun isInterruption(e: Throwable): Boolean =
    generateSequence(e) { it.cause }
        .any { it is InterruptedException || it is InterruptedIOException }

/** The most specific cause of [e], as `ExceptionName: message`. */
internal fun describeRootCause(e: Throwable): String {
    val root: Throwable = generateSequence(e) { it.cause }.last()
    return "${root.javaClass.simpleName}: ${root.message}"
}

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

/**
 * True when the key exchange ended because the server's signature of the exchange did not verify
 * with the host key, or the host key of the certificate, that the server presented: whoever
 * answered knows the public key and does not hold the private key. The library reports it with
 * disconnect code 3 and the fixed beginning below, before the server key verifier is called, and
 * only the key type after it varies.
 */
private fun hostKeyNotProven(e: SshException): Boolean =
    e.disconnectCode == SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED &&
        e.message.orEmpty().startsWith("$LIBRARY_CHECK_FAILED for key type=")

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
