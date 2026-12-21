/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.output.ConfigError
import io.airbyte.cdk.output.ConnectorError
import io.airbyte.cdk.output.ExceptionClassifier
import io.airbyte.cdk.output.TransientError
import jakarta.inject.Singleton

/**
 * Marks every error that the SSH tunnel code of the CDK throws on purpose, with a message of its
 * own that says what happened to the tunnel and what to change:
 * - a jump server that cannot be reached when a tunnel is opened, and a lost tunnel that is not
 *   back within the wait of a caller: [SshTunnelTransientErrorException];
 * - a mistake in the tunnel settings: [SshTunnelConfigErrorException]. The connection timed out,
 *   the host key or the host certificate of the bastion is not trusted or not proven, the login is
 *   refused, the private key or its passphrase cannot be used, a Trusted Host Keys or Trusted Host
 *   CA Keys line is not understood, a `tunnel_method` key is misspelled or its value is not valid.
 *
 * An error is recognised by this type, never by its message: `e is SshTunnelError`, for an
 * exception and for each of its causes. The two classes are the only implementations, and only the
 * CDK makes them. They extend [ConfigErrorException] and [TransientErrorException], so code that
 * catches those types catches these as before.
 *
 * [SshTunnelExceptionClassifier] reports such an error with its own type and message, ahead of the
 * classifiers of the connector.
 */
sealed interface SshTunnelError

/** A [ConfigErrorException] of the SSH tunnel code; see [SshTunnelError]. */
class SshTunnelConfigErrorException
internal constructor(
    displayMessage: String,
    exception: Throwable? = null,
) : ConfigErrorException(displayMessage, exception), SshTunnelError

/** A [TransientErrorException] of the SSH tunnel code; see [SshTunnelError]. */
class SshTunnelTransientErrorException
internal constructor(
    displayMessage: String,
    exception: Throwable? = null,
) : TransientErrorException(displayMessage, exception), SshTunnelError

/**
 * The order of [SshTunnelExceptionClassifier]: the lowest there is, so that it is asked before
 * every other classifier. Reserved for it: no classifier of a connector takes this order.
 */
const val SSH_TUNNEL_CLASSIFIER_ORDER: Int = Int.MIN_VALUE

/**
 * Reports an [SshTunnelError] as what it is: a [ConfigError] or a [TransientError] with the message
 * of the error, which names the tunnel. It answers for the outermost [SshTunnelError] among an
 * exception and its causes, and has no answer for an exception without one.
 *
 * It is asked first, see [SSH_TUNNEL_CLASSIFIER_ORDER], and its order is not a setting. A connector
 * can order its `RegexExceptionClassifier` before the `DefaultExceptionClassifier`, and its rules
 * are tried on the messages of the causes as well: the cause of an unreachable jump server is a
 * "Connection refused", which a rule for the database would take for the database. With this
 * classifier a rule of a connector neither reclassifies nor rewords a tunnel error, and a connector
 * needs no rule for one.
 *
 * The outermost error is the answer wherever it is in the chain: also under the exception with
 * which the connector runner wraps a failed start of an operation, and under an exception of a
 * dependency injection container or of a connector.
 *
 * This is a bean of every connector that uses the CDK, source or destination: both report failures
 * through the same `ExceptionHandler`. A connector that must classify tunnel errors itself replaces
 * the bean, with `@Replaces(SshTunnelExceptionClassifier::class)` on a classifier of its own.
 */
@Singleton
class SshTunnelExceptionClassifier : ExceptionClassifier {
    override val orderValue: Int = SSH_TUNNEL_CLASSIFIER_ORDER

    override fun classify(e: Throwable): ConnectorError? {
        val error: Throwable = ExceptionClassifier.unwind(e) { it is SshTunnelError } ?: return null
        return when (error as SshTunnelError) {
            is SshTunnelConfigErrorException -> ConfigError(error.message.orEmpty())
            is SshTunnelTransientErrorException -> TransientError(error.message.orEmpty())
        }
    }
}
