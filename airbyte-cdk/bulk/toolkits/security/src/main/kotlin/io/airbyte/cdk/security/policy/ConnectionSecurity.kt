/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.policy

/**
 * What a connector states about the connection it is about to open. The connector decides these
 * values; the toolkit does not infer them from a mode name or a property.
 *
 * Rules a caller must know:
 * - Compute [encrypted] from the effective driver properties, after any user parameters were merged
 *   into them.
 * - A mode in which the driver can fall back to plain text is not encrypted: pass `false` for it.
 * - [encryptedModes] is printed in the message and in the log. Pass constants of the connector,
 *   never a value from the configuration.
 * - A connector without an SSH tunnel setting has no tunnel: [tunnelled] with [tunnelAvailable]
 *   `false` is a mistake in the connector, and the constructor refuses it with an
 *   `IllegalArgumentException`.
 */
data class ConnectionSecurity(
    /** True when this configuration cannot produce an unencrypted connection to the database. */
    val encrypted: Boolean,
    /** True when the connection goes through an SSH tunnel. */
    val tunnelled: Boolean,
    /** True when the connector has an SSH tunnel setting; selects the message. */
    val tunnelAvailable: Boolean = true,
    /** Names of the connector's encrypting modes, listed in the hint. May be empty. */
    val encryptedModes: List<String> = emptyList(),
) {
    init {
        require(!tunnelled || tunnelAvailable) {
            "tunnelled = true needs tunnelAvailable = true: a connector without an SSH tunnel " +
                "setting cannot have a tunnel"
        }
    }
}
