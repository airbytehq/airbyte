/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.jdbc

import io.airbyte.cdk.command.JdbcSourceConfiguration
import io.airbyte.cdk.ssh.SshTunnelEndpoint
import io.airbyte.cdk.ssh.SshTunnelManager
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.cdk.ssh.createTunnelSession
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.DriverManager
import java.util.*
import java.util.function.Supplier
import org.apache.sshd.common.util.net.SshdSocketAddress

private val log = KotlinLogging.logger {}

/**
 * Factory for creating [java.sql.Connection], with possible SSH tunneling.
 *
 * The SSH tunnel, if there is one, is owned by the [SshTunnelManager] of the configuration, not by
 * this object: every factory that is made for an equal configuration, and everything else in the
 * process that asks for the same tunnel, shares one SSH session. The manager re-establishes a lost
 * session on the same local port and closes the tunnel when the process exits.
 */
@Singleton
open class JdbcConnectionFactory(
    val config: JdbcSourceConfiguration,
) : Supplier<Connection> {

    /** The owner of the SSH tunnel of [config]. Without a tunnel it hands out the database. */
    val tunnelManager: SshTunnelManager
        get() = SshTunnelManager.of(config)

    /** The latest [TunnelSession] that [ensureTunnelSession] made, and the endpoint it is for. */
    @Volatile private var sessionOfEndpoint: Pair<SshTunnelEndpoint, TunnelSession>? = null

    /**
     * Makes sure that the tunnel is usable, opening it if needed and waiting for it when it is
     * being re-established, and returns the endpoint to connect to: the local end of the tunnel, or
     * the database host and port as configured when there is no tunnel. The same as
     * `tunnelManager.endpoint()`, which also says what it throws.
     *
     * This is what a connector reads the host and the port from, for a CDC engine for example.
     */
    fun tunnelEndpoint(): SshTunnelEndpoint = tunnelManager.endpoint()

    /**
     * The older form of [tunnelEndpoint], kept for the callers that read `address.hostName` and
     * `address.port`. The returned session is a snapshot of the endpoint; the tunnel belongs to
     * [tunnelManager], and closing the session closes nothing. [get] builds the JDBC URL from this
     * address, as it always did.
     */
    fun ensureTunnelSession(): TunnelSession {
        val endpoint: SshTunnelEndpoint = tunnelEndpoint()
        sessionOfEndpoint?.let { (madeFor, session) -> if (madeFor == endpoint) return session }
        // The address is resolved here, once per endpoint and factory.
        val remote = SshdSocketAddress(config.realHost, config.realPort)
        val session: TunnelSession =
            createTunnelSession(remote, config.sshTunnel, config.sshConnectionOptions)
        sessionOfEndpoint = endpoint to session
        return session
    }

    override fun get(): Connection {
        val tunnelSession: TunnelSession = ensureTunnelSession()
        val jdbcUrl: String =
            String.format(
                config.jdbcUrlFmt,
                tunnelSession.address.hostName,
                tunnelSession.address.port,
            )
        log.info { "Creating new connection for '$jdbcUrl'." }
        val props = Properties().apply { putAll(config.jdbcProperties) }
        return DriverManager.getConnection(jdbcUrl, props).also { it.isReadOnly = true }
    }
}
