/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2

import java.security.Security

/**
 * Keeps the TLS behavior the connector had on its previous base image.
 *
 * JDK 21.0.10 added `TLS_RSA_*` (static-RSA key exchange cipher suites) and the SHA-1 handshake
 * signature schemes to `jdk.tls.disabledAlgorithms`. A SQL Server instance that only offers those
 * can no longer complete the TLS handshake, which SQL Server performs for the login packet in every
 * encryption mode. [install] removes exactly those entries again, so that the connector keeps
 * connecting to the instances it could connect to before the JDK upgrade.
 *
 * This is temporary: the next major version of the connector removes it.
 */
object TlsCompatibility {

    const val DISABLED_ALGORITHMS_PROPERTY = "jdk.tls.disabledAlgorithms"

    private val reEnabledEntries: Set<String> =
        setOf(
                "TLS_RSA_*",
                "rsa_pkcs1_sha1 usage HandshakeSignature",
                "ecdsa_sha1 usage HandshakeSignature",
                "dsa_sha1 usage HandshakeSignature",
            )
            .map(::normalize)
            .toSet()

    /**
     * Returns [current], a `jdk.tls.disabledAlgorithms` value, without its `TLS_RSA_*` and SHA-1
     * `HandshakeSignature` entries. All other entries are kept, in their original order.
     */
    fun relaxDisabledAlgorithms(current: String): String =
        current
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && normalize(it) !in reEnabledEntries }
            .joinToString(", ")

    /**
     * Re-enables the static-RSA cipher suites and the SHA-1 handshake signatures when the JDK
     * disables them by default. Must run before anything in the JVM initializes TLS.
     */
    fun install() {
        val current: String = Security.getProperty(DISABLED_ALGORITHMS_PROPERTY) ?: return
        val relaxed: String = relaxDisabledAlgorithms(current)
        if (relaxed != current) {
            Security.setProperty(DISABLED_ALGORITHMS_PROPERTY, relaxed)
        }
    }

    private fun normalize(entry: String): String =
        entry.trim().split(Regex("""\s+""")).joinToString(" ").lowercase()
}
