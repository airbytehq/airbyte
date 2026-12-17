/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.policy

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging

private val log = KotlinLogging.logger {}

/**
 * The rule for Airbyte Cloud: a connection to the database is encrypted, or it goes through an SSH
 * tunnel.
 *
 * Rules a caller must know:
 * - Nothing calls [enforce] for the connector. Call it on every operation that has a configuration
 *   (check, discover, read, write). The last statement of the configuration factory's
 *   `makeWithoutExceptionHandling` is such a place, for a source and for a destination.
 * - The connector states the facts in a [ConnectionSecurity]; this object reads no configuration
 *   and no driver property.
 * - Without [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT], [enforce] does nothing.
 * - The rule asks for encryption. It does not ask for certificate verification.
 */
object CloudConnectionPolicy {

    /** The message for a connector that has an SSH tunnel setting. */
    const val MESSAGE: String =
        "Connection from Airbyte Cloud requires SSL encryption or an SSH tunnel."

    /** The message for a connector that has no SSH tunnel setting. */
    const val MESSAGE_NO_TUNNEL: String = "Connection from Airbyte Cloud requires SSL encryption."

    /**
     * The start of the log line that [Enforcement.WARN] writes. It never changes within a release,
     * so that the occurrences can be counted in logs.
     */
    const val WARNING_PREFIX: String = "Cloud connection policy not satisfied:"

    /** What [enforce] does on Airbyte Cloud when the rule is not satisfied. */
    enum class Enforcement {
        /** Refuse the configuration. */
        FAIL,
        /** Log one warning and continue. */
        WARN,
    }

    /** True when [security] is encrypted or tunnelled. Independent of the deployment. */
    fun isSatisfied(security: ConnectionSecurity): Boolean =
        security.encrypted || security.tunnelled

    /**
     * Applies the rule on Airbyte Cloud; does nothing elsewhere.
     *
     * When the rule is not satisfied, the text is [MESSAGE], or [MESSAGE_NO_TUNNEL] when
     * [ConnectionSecurity.tunnelAvailable] is false, followed by one sentence that lists
     * [ConnectionSecurity.encryptedModes] when there are any. Under [Enforcement.WARN] the same
     * text is logged once at warning level after [WARNING_PREFIX].
     *
     * @param security what the connector states about the connection.
     * @param featureFlags the active feature flags; the rule applies only with
     *   [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT].
     * @param enforcement [Enforcement.FAIL] unless the connector asks for a warning.
     * @throws ConfigErrorException under [Enforcement.FAIL] when the rule is not satisfied.
     */
    fun enforce(
        security: ConnectionSecurity,
        featureFlags: Set<FeatureFlag>,
        enforcement: Enforcement = Enforcement.FAIL,
    ) {
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT !in featureFlags || isSatisfied(security)) {
            return
        }
        val message: String = messageFor(security)
        when (enforcement) {
            Enforcement.FAIL -> throw ConfigErrorException(message)
            Enforcement.WARN -> log.warn { "$WARNING_PREFIX $message" }
        }
    }

    /** The text for a [security] that does not satisfy the rule. */
    internal fun messageFor(security: ConnectionSecurity): String {
        val rule: String = if (security.tunnelAvailable) MESSAGE else MESSAGE_NO_TUNNEL
        if (security.encryptedModes.isEmpty()) {
            return rule
        }
        return "$rule Select one of these modes: ${security.encryptedModes.joinToString(", ")}."
    }
}

/**
 * True for a configured SSH tunnel; false for null and for [SshNoTunnelMethod].
 *
 * The result is the `tunnelled` value of [ConnectionSecurity] and of the host check.
 */
fun SshTunnelMethodConfiguration?.isTunnel(): Boolean = this != null && this !is SshNoTunnelMethod
