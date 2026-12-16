/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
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
 * Encapsulates a possible SSH tunnel.
 *
 * Create using [createTunnelSession].
 */
class TunnelSession
internal constructor(
    val address: InetSocketAddress,
    private val client: SshClient?,
    private val clientSession: ClientSession?,
) : AutoCloseable {
    override fun close() {
        clientSession?.let {
            log.info { "Closing SSH client session." }
            it.close()
        }
        client?.let {
            log.info { "Closing SSH client." }
            it.stop()
        }
    }
}

fun startTunnelAndGetEndpoint(
    ssh: SshTunnelMethodConfiguration,
    hostname: String,
    port: Int,
): String =
    when (ssh) {
        is SshKeyAuthTunnelMethod,
        is SshPasswordAuthTunnelMethod -> {
            val remote = SshdSocketAddress(hostname, port)
            val sshConnectionOptions: SshConnectionOptions =
                SshConnectionOptions.fromAdditionalProperties(emptyMap())
            val tunnel = createTunnelSession(remote, ssh, sshConnectionOptions)
            "${tunnel.address.hostName}:${tunnel.address.port}"
        }
        is SshNoTunnelMethod -> "$hostname:$port"
    }

/** Creates an open [TunnelSession]. */
fun createTunnelSession(
    remote: SshdSocketAddress,
    sshTunnel: SshTunnelMethodConfiguration?,
    connectionOptions: SshConnectionOptions,
): TunnelSession =
    openTunnelSession(
        remote,
        sshTunnel,
        connectionOptions,
        sshTunnel?.trustSettings() ?: SshTrustSettings.NONE,
    )

/**
 * The settings of [SshTunnelMethodConfiguration] that decide which bastion is trusted and how the
 * private key is read.
 */
private fun SshTunnelMethodConfiguration.trustSettings(): SshTrustSettings =
    when (this) {
        is SshKeyAuthTunnelMethod ->
            SshTrustSettings(trustedHostKeys, trustedHostCaKeys, sshKeyPassphrase)
        is SshPasswordAuthTunnelMethod -> SshTrustSettings(trustedHostKeys, trustedHostCaKeys)
        SshNoTunnelMethod -> SshTrustSettings.NONE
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
 * Creates an open [TunnelSession] to the bastion of [sshTunnel].
 * - The bastion's identity is verified against [trustSettings] by an [SshHostKeyVerifier].
 * - The client authenticates with the configured private key or password and with nothing else: see
 *   [createClient] for what is switched off.
 * - Configuration mistakes surface as [ConfigErrorException], see [mapSshTunnelFailure] and
 *   [SshPrivateKeyLoader].
 */
internal fun openTunnelSession(
    remote: SshdSocketAddress,
    sshTunnel: SshTunnelMethodConfiguration?,
    connectionOptions: SshConnectionOptions,
    trustSettings: SshTrustSettings,
): TunnelSession {
    val bastion: Bastion =
        when (sshTunnel) {
            SshNoTunnelMethod -> return TunnelSession(remote.toInetSocketAddress(), null, null)
            null -> TODO("unreachable code")
            is SshKeyAuthTunnelMethod ->
                Bastion(dialledHost(sshTunnel.host), sshTunnel.port, sshTunnel.user.trim())
            is SshPasswordAuthTunnelMethod ->
                Bastion(dialledHost(sshTunnel.host), sshTunnel.port, sshTunnel.user.trim())
        }
    // Mistakes in the pasted keys are reported before anything is sent to the bastion.
    val trust: SshTrustedHostMaterial =
        SshTrustedHostMaterial.parse(trustSettings.trustedHostKeys, trustSettings.trustedHostCaKeys)
    log.info { "Creating SSH client." }
    val client: SshClient = createClient(connectionOptions)
    val verifier: SshHostKeyVerifier = client.trustBastion(trust, bastion.host)
    // So is a private key that cannot be read.
    val keyPair: KeyPair? =
        (sshTunnel as? SshKeyAuthTunnelMethod)?.let {
            SshPrivateKeyLoader.load(it.key, trustSettings.sshKeyPassphrase)
        }
    try {
        client.start()
        // Create session.
        log.info { "Creating SSH client session." }
        val connectFuture: ConnectFuture = client.connect(bastion.user, bastion.host, bastion.port)
        val session: ClientSession = connectFuture.verify(tunnelSessionTimeout).session
        when (sshTunnel) {
            is SshKeyAuthTunnelMethod -> session.addPublicKeyIdentity(checkNotNull(keyPair))
            is SshPasswordAuthTunnelMethod -> session.addPasswordIdentity(sshTunnel.password)
            SshNoTunnelMethod -> Unit
        }
        session.auth().verify(tunnelSessionTimeout)
        log.info { "Established tunneling session to $remote." }
        // Start port forwarding.
        val localhost: String = SshdSocketAddress.LOCALHOST_ADDRESS.hostName
        val address: SshdSocketAddress =
            session.startLocalPortForwarding(
                SshdSocketAddress(InetSocketAddress.createUnresolved(localhost, 0)),
                remote,
            )
        log.info { "Port forwarding started on $address." }
        return TunnelSession(address.toInetSocketAddress(), client, session)
    } catch (e: SshException) {
        throw mapSshTunnelFailure(
            e,
            verifier,
            bastion.user,
            authentication = if (sshTunnel is SshKeyAuthTunnelMethod) "private key" else "password",
        )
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
    Security.addProvider(BouncyCastleProvider())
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
    return client
}
