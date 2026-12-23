/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

/**
 * What one encryption mode of a database does, as the driver of the database documents it for the
 * settings that the mode stands for.
 *
 * [encrypts] is a guarantee: the mode never gives a session that is not encrypted. A mode without
 * that guarantee can still encrypt, depending on the server; [encryptsWhenOffered] and
 * [encryptsWhenRequired] say when.
 */
data class TlsModeContract(
    /** The mode's value in the connector configuration. The key of the parity matrix. */
    val mode: String,
    /** True when the mode fails rather than open a session that is not encrypted. */
    val encrypts: Boolean,
    /** True when the mode refuses a server certificate that no trusted authority signed. */
    val verifiesChain: Boolean,
    /** True when the mode refuses a server certificate that is for another host name. */
    val verifiesHostName: Boolean,
    /** True when the mode has a setting for the CA certificate. */
    val takesCaCertificate: Boolean,
    /** True when the mode has settings for a client certificate and its key. */
    val takesClientCertificate: Boolean,
    /**
     * True when the session is encrypted with a server that takes both TLS and plain connections.
     */
    val encryptsWhenOffered: Boolean = encrypts,
    /**
     * True when the mode connects, encrypted, to a server that refuses plain connections. False:
     * the connection fails.
     */
    val encryptsWhenRequired: Boolean = encrypts,
) {
    init {
        require(mode.isNotBlank() && '/' !in mode) { "a mode name is not blank and has no '/'" }
        require(!encrypts || (encryptsWhenOffered && encryptsWhenRequired)) {
            "$mode: a mode that always encrypts also encrypts when the server offers TLS " +
                "and when it requires TLS"
        }
        require(encrypts || !(verifiesChain || verifiesHostName)) {
            "$mode: only a mode that always encrypts can promise to verify the server"
        }
    }
}

/**
 * The contract of one database, shared by its source and its destination.
 *
 * Both connectors of a pair pass the same object to [TlsConformanceTest], so that their results
 * have the same modes and the same cases.
 */
interface TlsContract {
    /** The name of the database in the result file: lower case, no spaces. */
    val database: String

    /** The modes, in the order of the result matrix. */
    val modes: List<TlsModeContract>
}
