/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import io.airbyte.cdk.security.certs.TestIdentity

/** The certificate a [TlsDatabaseFixture] server presents. */
enum class ServerCertificate {
    /**
     * Signed by the trusted authority, valid now, with subject alternative names for `localhost`,
     * `127.0.0.1`, `::1`, the host of the fixture, and the IPv4 addresses of this machine that are
     * not loopback addresses.
     */
    VALID,

    /** Signed by the trusted authority and valid now, for the name `other.invalid` only. */
    WRONG_HOST,

    /** Signed by the trusted authority for the names of [VALID]; its validity ended an hour ago. */
    EXPIRED,

    /** For the names of [VALID] and valid now, signed by an authority the client does not know. */
    OTHER_CA,
}

/** Whether a [TlsDatabaseFixture] server takes TLS and plain connections. */
enum class ServerTls {
    /** The server has no TLS. */
    OFF,

    /** The server takes TLS connections and plain connections. */
    OFFERED,

    /** The server refuses plain connections. */
    REQUIRED,
}

/**
 * A database server with TLS that a test can reconfigure.
 *
 * The server runs in a container that the fixture starts on a random host port and removes in
 * [close]. All certificates and keys are created when the fixture starts; none is stored in the
 * repository. The fixture has no database driver: the test connects with the driver of the
 * connector under test.
 *
 * A new fixture presents [ServerCertificate.VALID], is in [ServerTls.OFFERED] and asks for no
 * client certificate. [present], [tls] and [requireClientCertificate] return when the server
 * applies the new setting to every new connection; connections that are open at that time keep the
 * old one, or are closed when the server has to restart. A fixture is not safe for use by several
 * threads.
 */
interface TlsDatabaseFixture : AutoCloseable {
    val host: String
    val port: Int
    val database: String
    val username: String
    val password: String

    /**
     * The CA that signed [ServerCertificate.VALID], [ServerCertificate.WRONG_HOST] and
     * [ServerCertificate.EXPIRED], and the client certificates the server accepts.
     */
    val trustedCaPem: String

    /** A client identity the server accepts when it requires one. */
    val clientIdentity: TestIdentity

    /** Makes the server present this certificate (reload or restart). Default [VALID]. */
    fun present(certificate: ServerCertificate)

    /**
     * OFF: the server has no TLS. OFFERED: TLS and plain connections. REQUIRED: plain connections
     * are refused. Default OFFERED.
     *
     * @throws UnsupportedOperationException when the database cannot run in [mode].
     */
    fun tls(mode: ServerTls)

    /**
     * Makes the server refuse a TLS connection without a client certificate that [trustedCaPem]
     * signed.
     *
     * @throws UnsupportedOperationException for `true` when the database has no client
     *   certificates.
     */
    fun requireClientCertificate(required: Boolean)

    /** SQL that returns `true`/`1` when the session that runs it is encrypted. */
    val sessionEncryptedQuery: String

    /**
     * Runs [sql] in [database] as [username] with the client program inside the container, to
     * prepare what a test reads or writes: tables, rows, or the change data capture of the
     * database.
     *
     * The statements do not go through the TLS settings under test: they run whatever certificate
     * the server presents and whether or not it requires TLS or a client certificate. Each
     * statement is committed when it ends. The connector under test is not involved.
     *
     * @param sql one statement or several, in the syntax of the client program of the database.
     * @return what the statements returned, without column names: one line for each row, the
     *   columns separated by `|`.
     * @throws IllegalStateException when the server refuses a statement; the statements before it
     *   stay committed.
     */
    fun runSql(sql: String): String
}
