/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.Security
import java.time.Duration
import kotlin.time.toJavaDuration
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver
import org.apache.sshd.client.future.ConnectFuture
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.SshException
import org.apache.sshd.common.keyprovider.KeyIdentityProvider
import org.apache.sshd.common.session.SessionHeartbeatController
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.bouncycastle.jce.provider.BouncyCastleProvider

private val log = KotlinLogging.logger {}

/**
 * A handle on a possible SSH tunnel: the [address] to connect to, and [close].
 *
 * Legacy type, kept for the callers of [createTunnelSession] and of
 * `JdbcConnectionFactory.ensureTunnelSession()`. It is a snapshot: [address] is read once. The
 * address of a tunnel does not change while its [SshTunnelManager] is open, a lost SSH session is
 * re-established on the same local port, so the snapshot stays valid.
 *
 * New code asks an [SshTunnelManager] for its [SshTunnelManager.endpoint] instead.
 */
class TunnelSession
internal constructor(
    val address: InetSocketAddress,
    /** What [close] closes: one bastion connection, or the manager that owns it. Null: nothing. */
    private val resource: AutoCloseable?,
) : AutoCloseable {
    /**
     * Closes the tunnel. A session from [createTunnelSession] shares its tunnel with every other
     * caller that asked for the same configuration, and this closes it for all of them. Tunnels
     * that are left open are closed when the process exits. Calling it twice is harmless.
     */
    override fun close() {
        resource?.close()
    }
}

/**
 * Returns `host:port` of the endpoint to connect to: the local end of the SSH tunnel of [ssh], or
 * [hostname] and [port] when [ssh] is [SshNoTunnelMethod].
 *
 * Legacy entry point, kept for the connectors that call it. It is the same as
 * `SshTunnelManager.of(hostname, port, ssh).endpoint().toString()`, which new code calls directly:
 * see [SshTunnelManager]. The tunnel is owned by the manager, shared with every caller of an equal
 * configuration, re-established when its SSH session is lost, and closed when the process exits.
 */
fun startTunnelAndGetEndpoint(
    ssh: SshTunnelMethodConfiguration,
    hostname: String,
    port: Int,
): String = SshTunnelManager.of(hostname, port, ssh).endpoint().toString()

/**
 * Returns a [TunnelSession] on the open tunnel of this configuration.
 *
 * Legacy entry point, kept for the connectors that call it. New code calls
 * `SshTunnelManager.of(remote.hostName, remote.port, sshTunnel, connectionOptions).endpoint()`: see
 * [SshTunnelManager]. This function goes through the same manager, so calling it twice for equal
 * arguments returns two sessions on ONE tunnel, where it opened two before.
 */
fun createTunnelSession(
    remote: SshdSocketAddress,
    sshTunnel: SshTunnelMethodConfiguration?,
    connectionOptions: SshConnectionOptions,
): TunnelSession {
    val manager: SshTunnelManager =
        SshTunnelManager.of(remote.hostName, remote.port, sshTunnel, connectionOptions)
    if (!manager.isTunnelled) {
        return TunnelSession(remote.toInetSocketAddress(), null)
    }
    val endpoint: SshTunnelEndpoint = manager.endpoint()
    return TunnelSession(InetSocketAddress(endpoint.host, endpoint.port), manager)
}

/**
 * The settings of [SshTunnelMethodConfiguration] that decide which bastion is trusted and how the
 * private key is read.
 */
internal fun SshBastionTunnelMethod.trustSettings(): SshTrustSettings =
    when (this) {
        is SshKeyAuthTunnelMethod ->
            SshTrustSettings(trustedHostKeys, trustedHostCaKeys, sshKeyPassphrase)
        is SshPasswordAuthTunnelMethod -> SshTrustSettings(trustedHostKeys, trustedHostCaKeys)
    }

/**
 * What [openTunnelSession] needs beyond the tunnel method itself. Every value is pasted content,
 * never a path: nothing is read from the file system of the connector.
 */
internal data class SshTrustSettings(
    /** Public keys of the bastion, see [SshTrustedKeyParser]. Null or blank: not configured. */
    val trustedHostKeys: String? = null,
    /** Public keys of the host certificate authorities. Null or blank: not configured. */
    val trustedHostCaKeys: String? = null,
    /** Passphrase of the private key, for key authentication. Null or empty: no passphrase. */
    val sshKeyPassphrase: String? = null,
) {
    /** Never prints the passphrase. */
    override fun toString(): String =
        "SshTrustSettings(trustedHostKeys=${describe(trustedHostKeys)}, " +
            "trustedHostCaKeys=${describe(trustedHostCaKeys)}, " +
            "sshKeyPassphrase=${describe(sshKeyPassphrase)})"

    private fun describe(value: String?): String = if (value.isNullOrBlank()) "unset" else "set"

    companion object {
        val NONE = SshTrustSettings()
    }
}

/**
 * Opens ONE connection to the bastion of [sshTunnel] and returns a [TunnelSession] that owns it,
 * with explicit [trustSettings]. No manager, no registry, no reconnect: [SshTunnelManager] is what
 * connectors use. See [SshTunnelConnector] for what a connection does.
 */
internal fun openTunnelSession(
    remote: SshdSocketAddress,
    sshTunnel: SshTunnelMethodConfiguration?,
    connectionOptions: SshConnectionOptions,
    trustSettings: SshTrustSettings,
): TunnelSession =
    when (sshTunnel) {
        null,
        SshNoTunnelMethod -> TunnelSession(remote.toInetSocketAddress(), null)
        is SshBastionTunnelMethod -> {
            val connection: SshTunnelConnection =
                SshTunnelConnector(remote, sshTunnel, connectionOptions, trustSettings).connect()
            TunnelSession(connection.localAddress.toInetSocketAddress(), connection)
        }
    }

/**
 * One live connection to a bastion: the started [client], its authenticated [session] and the
 * forwarder that listens on [localAddress]. Made by [SshTunnelConnector.connect].
 */
internal class SshTunnelConnection(
    val client: SshClient,
    val session: ClientSession,
    /** The loopback address and port on which the forwarder listens. */
    val localAddress: SshdSocketAddress,
) : AutoCloseable {
    val openedAtNanos: Long = System.nanoTime()

    /** False once the SSH session is closed or closing, whoever closed it. */
    val isOpen: Boolean
        get() = session.isOpen

    /**
     * Calls [listener] once when the SSH session is closed, by either side or by a failure. It runs
     * on a thread of the SSH client and must not block; it runs at once when the session is closed
     * already.
     */
    fun onClosed(listener: () -> Unit) {
        session.addCloseFutureListener { listener() }
    }

    /**
     * Closes the session and stops the client, which ends its threads and frees the local port.
     * Both waits are bounded. Calling it twice is harmless.
     */
    override fun close() {
        log.info { "Closing SSH client session." }
        try {
            session.close(true).await(closeTimeout)
        } catch (e: Exception) {
            log.debug { "The SSH client session was not closed cleanly: ${e.javaClass.name}." }
        }
        log.info { "Closing SSH client." }
        client.stop()
    }
}

/** The local port of a tunnel could not be bound again after its SSH session was lost. */
internal class SshTunnelLocalPortUnavailableException(val port: Int, cause: Throwable) :
    RuntimeException("The local port $port of the SSH tunnel cannot be bound.", cause)

/**
 * Opens connections to the bastion of [method], each with a forwarder to [remote].
 * - Mistakes in the pasted keys and a private key that cannot be read are reported by the
 *   constructor, before anything is sent to the bastion. They are parsed once: a reconnect reads
 *   nothing again.
 * - The bastion's identity is verified against [trustSettings] by a new [SshHostKeyVerifier] on
 *   every [connect], the first one and every later one alike.
 * - The client authenticates with the configured private key or password and with nothing else: see
 *   [createClient] for what is switched off.
 * - Configuration mistakes surface as [ConfigErrorException], see [mapSshTunnelFailure] and
 *   [SshPrivateKeyLoader].
 * - A [connect] that fails stops the client it started: no thread and no bound port is left.
 */
internal class SshTunnelConnector(
    private val remote: SshdSocketAddress,
    private val method: SshBastionTunnelMethod,
    private val connectionOptions: SshConnectionOptions,
    trustSettings: SshTrustSettings,
    /** Shared by every [connect], so that a bastion that is not verified is reported once. */
    private val unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
) {
    private val bastion = Bastion(dialledHost(method.host), method.port, method.user.trim())
    private val trust: SshTrustedHostMaterial
    private val keyPair: KeyPair?

    init {
        Security.addProvider(BouncyCastleProvider())
        trust =
            SshTrustedHostMaterial.parse(
                trustSettings.trustedHostKeys,
                trustSettings.trustedHostCaKeys,
            )
        keyPair =
            (method as? SshKeyAuthTunnelMethod)?.let {
                SshPrivateKeyLoader.load(it.key, trustSettings.sshKeyPassphrase)
            }
    }

    /** `host:port` of the bastion, for messages. */
    val bastionAddress: String
        get() = "${bastion.host}:${bastion.port}"

    /**
     * Opens a connection.
     *
     * @param localPort the loopback port on which the forwarder must listen; 0 for any free port. A
     *   given port that cannot be bound is a [SshTunnelLocalPortUnavailableException]: the
     *   forwarder never listens on another port than the one asked for.
     * @param onClientStarted called with the client once it is started and before it connects. The
     *   caller may keep it to stop a connection attempt from another thread, and may throw to end
     *   the attempt.
     */
    fun connect(
        localPort: Int = 0,
        onClientStarted: (SshClient) -> Unit = {},
    ): SshTunnelConnection {
        log.info { "Creating SSH client." }
        val client: SshClient = createClient(connectionOptions)
        val verifier: SshHostKeyVerifier =
            client.trustBastion(trust, bastion.host, unverifiedWarnings)
        try {
            client.start()
            onClientStarted(client)
            // Create session.
            log.info { "Creating SSH client session." }
            val connectFuture: ConnectFuture =
                client.connect(bastion.user, bastion.host, bastion.port)
            val session: ClientSession = connectFuture.verify(tunnelSessionTimeout).session
            when (method) {
                is SshKeyAuthTunnelMethod -> session.addPublicKeyIdentity(checkNotNull(keyPair))
                is SshPasswordAuthTunnelMethod -> session.addPasswordIdentity(method.password)
            }
            session.auth().verify(tunnelSessionTimeout)
            log.info { "Established tunneling session to $remote." }
            // Start port forwarding.
            val localhost: String = SshdSocketAddress.LOCALHOST_ADDRESS.hostName
            val local = SshdSocketAddress(InetSocketAddress.createUnresolved(localhost, localPort))
            val address: SshdSocketAddress =
                try {
                    session.startLocalPortForwarding(local, remote)
                } catch (e: IOException) {
                    // Nothing is sent to the bastion to start a local forwarder: with a given
                    // port, an I/O failure here is the bind.
                    throw if (localPort == 0) e
                    else SshTunnelLocalPortUnavailableException(localPort, e)
                }
            log.info { "Port forwarding started on $address." }
            return SshTunnelConnection(client, session, address)
        } catch (e: Throwable) {
            // Whatever failed, the started client must not outlive this call.
            try {
                client.stop()
            } catch (stopFailure: Exception) {
                e.addSuppressed(stopFailure)
            }
            throw when (e) {
                is SshException ->
                    mapSshTunnelFailure(
                        e,
                        verifier,
                        bastion.user,
                        authentication =
                            if (method is SshKeyAuthTunnelMethod) "private key" else "password",
                    )
                else -> e
            }
        }
    }
}

/**
 * The host name to dial, in lower case as OpenSSH dials it. Host names do not depend on case, but
 * the principals of a host certificate are compared with the dialled name character by character,
 * by the library and by [SshHostKeyVerifier]: a name typed with capitals would never match.
 */
private fun dialledHost(configuredHost: String): String = configuredHost.trim().lowercase()

private data class Bastion(val host: String, val port: Int, val user: String)

const val SSH_TIMEOUT_DISPLAY_MESSAGE: String =
    "Timed out while opening a SSH Tunnel. " +
        "Please double check the given SSH configurations and try again."

private val tunnelSessionTimeout: Duration = Duration.ofMillis(15_000)

/** Upper bound of each wait in [SshTunnelConnection.close]; closing is immediate in practice. */
private val closeTimeout: Duration = Duration.ofSeconds(5)

/**
 * Creates the client, not started yet.
 *
 * `SshClient.setUpDefaultClient()` is set up like the `ssh` command of a logged-in user: it offers
 * the identities in `~/.ssh/id_*` to the server, on top of the configured key or password, and it
 * applies `~/.ssh/config` (host aliases, `HostName`, `IdentityFile`, `ProxyJump`) to the host it is
 * asked to dial. A connector has no such user: both are switched off here, before `start()`, which
 * installs the identity file watcher when no key identity provider is set. No SSH agent is used
 * either; that is the library default (`agentFactory` is null) and must stay so.
 */
private fun createClient(connectionOptions: SshConnectionOptions): SshClient {
    val client: SshClient = SshClient.setUpDefaultClient()
    client.hostConfigEntryResolver = HostConfigEntryResolver.EMPTY
    client.keyIdentityProvider = KeyIdentityProvider.EMPTY_KEYS_PROVIDER
    client.forwardingFilter = AcceptAllForwardingFilter.INSTANCE
    // Session level heartbeat using SSH_MSG_IGNORE every second.
    client.setSessionHeartbeat(
        SessionHeartbeatController.HeartbeatType.IGNORE,
        connectionOptions.sessionHeartbeatInterval.toJavaDuration(),
    )
    // idle-timeout zero indicates NoTimeout.
    CoreModuleProperties.IDLE_TIMEOUT[client] = connectionOptions.idleTimeout.toJavaDuration()
    // Use tcp keep-alive mechanism.
    CoreModuleProperties.SOCKET_KEEPALIVE[client] = true
    // Additional delay used for ChannelOutputStream to wait for space in the remote socket
    // send buffer.
    CoreModuleProperties.WAIT_FOR_SPACE_TIMEOUT[client] = Duration.ofMinutes(2)
    // Global keepalive message sent every 2 seconds.
    // This precedes the session level heartbeat.
    CoreModuleProperties.HEARTBEAT_INTERVAL[client] =
        connectionOptions.globalHeartbeatInterval.toJavaDuration()
    // How long stop() waits for the client to close; the library default is one minute.
    CoreModuleProperties.STOP_WAIT_TIME[client] = closeTimeout
    return client
}
