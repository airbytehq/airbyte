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
import java.util.concurrent.ConcurrentHashMap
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

    /**
     * Makes sure that the tunnel is usable, opening it or re-establishing it if needed, and returns
     * its address. Without a tunnel, the address is the database.
     *
     * Kept for the callers that read `address.hostName` and `address.port`, such as the CDC
     * operations of the connectors. The returned session is a snapshot of
     * `tunnelManager.endpoint()`; the tunnel belongs to [tunnelManager], and so does closing it.
     */
    fun ensureTunnelSession(): TunnelSession {
        val endpoint: SshTunnelEndpoint = tunnelManager.endpoint()
        return tunnelSessions.computeIfAbsent(endpoint) {
            val remote = SshdSocketAddress(config.realHost.trim(), config.realPort)
            createTunnelSession(remote, config.sshTunnel, config.sshConnectionOptions)
        }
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

    companion object {
        /**
         * The [TunnelSession] snapshot of every endpoint that was handed out, so that the address
         * of an endpoint is resolved once per process, as it always was.
         */
        private val tunnelSessions = ConcurrentHashMap<SshTunnelEndpoint, TunnelSession>()
    }
}
