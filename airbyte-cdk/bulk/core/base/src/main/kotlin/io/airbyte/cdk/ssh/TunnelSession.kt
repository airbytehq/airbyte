/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.BindException
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.Security
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.toJavaDuration
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.auth.UserAuthFactory
import org.apache.sshd.client.auth.keyboard.UserAuthKeyboardInteractive
import org.apache.sshd.client.auth.keyboard.UserAuthKeyboardInteractiveFactory
import org.apache.sshd.client.auth.password.PasswordIdentityProvider
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver
import org.apache.sshd.client.future.ConnectFuture
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.FactoryManager
import org.apache.sshd.common.SshException
import org.apache.sshd.common.io.IoAcceptor
import org.apache.sshd.common.io.IoHandler
import org.apache.sshd.common.io.IoServiceFactory
import org.apache.sshd.common.io.IoSession
import org.apache.sshd.common.keyprovider.KeyIdentityProvider
import org.apache.sshd.common.session.SessionContext
import org.apache.sshd.common.session.SessionHeartbeatController
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.mina.MinaServiceFactory
import org.apache.sshd.mina.MinaServiceFactoryFactory
import org.apache.sshd.mina.MinaSession
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.bouncycastle.jce.provider.BouncyCastleProvider

private val log = KotlinLogging.logger {}

/**
 * The address of a possible SSH tunnel.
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
    /** A bastion connection that this session owns alone; null when a manager owns the tunnel. */
    private val ownConnection: AutoCloseable?,
) : AutoCloseable {
    /**
     * Releases nothing for a session from [createTunnelSession] or from
     * `JdbcConnectionFactory.ensureTunnelSession()`: the tunnel belongs to its [SshTunnelManager],
     * which other callers of the same configuration share, and which closes it when the process
     * exits. To close a tunnel earlier, close its manager.
     */
    override fun close() {
        ownConnection?.close()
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
 * Returns a [TunnelSession] with the address of the open tunnel of this configuration.
 *
 * Legacy entry point, kept for the connectors that call it. New code calls
 * `SshTunnelManager.of(remote.hostName, remote.port, sshTunnel, connectionOptions).endpoint()`: see
 * [SshTunnelManager]. This function goes through the same manager, so calling it twice for equal
 * arguments returns two sessions on ONE tunnel, where it opened two before, and closing a session
 * does not close the tunnel.
 */
fun createTunnelSession(
    remote: SshdSocketAddress,
    sshTunnel: SshTunnelMethodConfiguration?,
    connectionOptions: SshConnectionOptions,
): TunnelSession {
    val manager: SshTunnelManager =
        SshTunnelManager.of(remote.hostName, remote.port, sshTunnel, connectionOptions)
    val endpoint: SshTunnelEndpoint = manager.endpoint()
    return TunnelSession(InetSocketAddress(endpoint.host, endpoint.port), null)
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
                try {
                    SshTunnelConnector(remote, sshTunnel, connectionOptions, trustSettings)
                        .connect()
                } catch (e: SshTunnelAttemptFailure) {
                    throw e.failure
                }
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
        close(SshHeldLog.NONE)
    }

    /** [close], with its log lines going through [logLines]. */
    fun close(logLines: SshHeldLog) {
        logLines.log { log.info { "Closing SSH client session." } }
        try {
            session.close(true).await(closeTimeout)
        } catch (e: Exception) {
            logLines.log {
                log.debug { "The SSH client session was not closed cleanly: ${e.javaClass.name}." }
            }
        }
        logLines.log { log.info { "Closing SSH client." } }
        client.stop()
    }
}

/**
 * Log lines that are written later, once the work that they describe is done.
 *
 * A connector logs to its standard output, and a log call does not return for as long as nobody
 * reads that output. [SshTunnelManager] therefore re-establishes a lost tunnel first and describes
 * it afterwards: the log calls of the first attempt are kept here and made by [release], in the
 * order in which they were handed in. From then on [log] makes a log call at once.
 *
 * Safe to use from any thread. No lock is held while a log call is made.
 */
internal class SshHeldLog {
    private val held = ArrayList<() -> Unit>()
    private var released = false

    /** Runs [line], which makes one log call: on [release], or now when that is over. */
    fun log(line: () -> Unit) {
        synchronized(this) {
            if (!released) {
                held.add(line)
                return
            }
        }
        line()
    }

    /** Makes the log calls that were kept. Calling it twice is harmless. */
    fun release() {
        val lines: List<() -> Unit> =
            synchronized(this) {
                released = true
                held.toList().also { held.clear() }
            }
        lines.forEach { it() }
    }

    companion object {
        /** Keeps nothing: every log call is made at once. */
        val NONE: SshHeldLog = SshHeldLog().also { it.release() }
    }
}

/**
 * Opens connections to the bastion of [method], each with a forwarder to [remote].
 * - Mistakes in the pasted keys and a private key that cannot be read are reported by the
 *   constructor, before anything is sent to the bastion. They are parsed once: a reconnect reads
 *   nothing again.
 * - The bastion's identity is verified against [trustSettings] by a new [SshHostKeyVerifier] on
 *   every [connect], the first one and every later one alike.
 * - The client authenticates with the configured private key or password and with nothing else: see
 *   [createClient] for what is switched off.
 * - A [connect] that fails throws an [SshTunnelAttemptFailure], which says what kind of failure it
 *   is and carries what the first connection of a tunnel throws: a [ConfigErrorException] for a
 *   configuration mistake and a [TransientErrorException] for a jump server that cannot be reached,
 *   see [classifySshTunnelFailure]. An interrupted thread and an [Error] are thrown as they are.
 * - A [connect] that fails stops the client it started: no thread and no bound port is left.
 * - The password is sent to the bastion at most once per connection, by the `keyboard-interactive`
 *   method or by the `password` method, see [SshSessionPassword].
 * - A session whose keep-alive requests stay unanswered for about [silentAfter] is closed by the
 *   client, see [createClient].
 * - What a [connect] logs, the warnings of its [SshHostKeyVerifier] included, goes through the
 *   [SshHeldLog] it is given: the caller decides whether a log call may come before the bastion is
 *   dialled.
 */
internal class SshTunnelConnector(
    private val remote: SshdSocketAddress,
    private val method: SshBastionTunnelMethod,
    private val connectionOptions: SshConnectionOptions,
    trustSettings: SshTrustSettings,
    /** Shared by every [connect], so that a bastion that is not verified is reported once. */
    private val unverifiedWarnings: SshUnverifiedHostKeyWarnings = SshUnverifiedHostKeyWarnings(),
    private val silentAfter: Duration = DEFAULT_SILENT_AFTER,
    /** How long the connection, and then the key exchange with the login, may each take. */
    private val timeout: Duration = DEFAULT_TIMEOUT,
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
     * @param localPort the loopback port on which the forwarder must listen; 0 for any free port.
     *   The forwarder never listens on another port than the one asked for: a port that something
     *   else holds is a failure of the kind [SshTunnelFailureKind.LOCAL_PORT_IN_USE].
     * @param logLines what the log lines of this attempt go through: [SshHeldLog.NONE] to log as
     *   things happen, or a log that the caller releases when the attempt is over
     * @param onClientStarted called with the client once it is started and before it connects. The
     *   caller may keep it to stop a connection attempt from another thread, and may throw to end
     *   the attempt; what it throws is thrown as it is.
     */
    fun connect(
        localPort: Int = 0,
        logLines: SshHeldLog = SshHeldLog.NONE,
        onClientStarted: (SshClient) -> Unit = {},
    ): SshTunnelConnection {
        logLines.log { log.info { "Creating SSH client." } }
        val client: SshClient = createClient(connectionOptions, silentAfter)
        val verifier: SshHostKeyVerifier =
            client.trustBastion(trust, bastion.host, unverifiedWarnings, logLines)
        var clientStarted = false
        try {
            client.start()
            onClientStarted(client)
            clientStarted = true
            // Create session.
            logLines.log { log.info { "Creating SSH client session." } }
            val connectFuture: ConnectFuture =
                client.connect(bastion.user, bastion.host, bastion.port)
            val session: ClientSession = connectFuture.verify(timeout).session
            when (method) {
                is SshKeyAuthTunnelMethod -> session.addPublicKeyIdentity(checkNotNull(keyPair))
                is SshPasswordAuthTunnelMethod ->
                    session.passwordIdentityProvider = SshSessionPassword(method.password)
            }
            session.auth().verify(timeout)
            logLines.log { log.info { "Established tunneling session to $remote." } }
            // Start port forwarding.
            val localhost: String = SshdSocketAddress.LOCALHOST_ADDRESS.hostName
            val local = SshdSocketAddress(InetSocketAddress.createUnresolved(localhost, localPort))
            val address: SshdSocketAddress = session.startLocalPortForwarding(local, remote)
            logLines.log { log.info { "Port forwarding started on $address." } }
            return SshTunnelConnection(client, session, address)
        } catch (e: Throwable) {
            // Whatever failed, the started client must not outlive this call.
            try {
                client.stop()
            } catch (stopFailure: Exception) {
                e.addSuppressed(stopFailure)
            }
            throw when {
                !clientStarted || e !is Exception || isInterruption(e) -> e
                e is SshException ->
                    classifySshTunnelFailure(
                        e,
                        verifier,
                        bastion.user,
                        authentication =
                            if (method is SshKeyAuthTunnelMethod) "private key" else "password",
                        bastion = bastionAddress,
                    )
                localPort != 0 &&
                    generateSequence<Throwable>(e) { it.cause }.any { it is BindException } ->
                    SshTunnelAttemptFailure(
                        SshTunnelFailureKind.LOCAL_PORT_IN_USE,
                        e,
                        "the local port $localPort is in use by something else",
                    )
                else ->
                    SshTunnelAttemptFailure(SshTunnelFailureKind.NETWORK, e, describeRootCause(e))
            }
        }
    }

    companion object {
        /** See [createClient]. */
        val DEFAULT_SILENT_AFTER: Duration = Duration.ofSeconds(30)
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(15)
    }
}

/**
 * The configured password of one session, for the authentication methods of the library. Both
 * `keyboard-interactive` and `password` ask for it, in that order, and one of them sends it.
 * - Every method gets the password, once, as long as `keyboard-interactive` has not sent it.
 * - Once `keyboard-interactive` has answered a password prompt with it, see [sshUserAuthFactories],
 *   no method gets it any more: the bastion has its answer.
 * - A `keyboard-interactive` exchange that asks for something else (a one-time code, a prompt that
 *   the library does not take for a password prompt) sends nothing, and the `password` method sends
 *   the password, as it always did.
 * - When the bastion takes the password and asks for one more method (a partial success), the
 *   password is handed out again: nothing was refused.
 */
internal class SshSessionPassword(private val password: String) : PasswordIdentityProvider {
    private val sent = AtomicBoolean()

    /** The `keyboard-interactive` method answered a password prompt with the password. */
    fun sentByKeyboardInteractive() {
        sent.set(true)
    }

    /** The bastion accepted what was sent and asks for another method as well. */
    fun acceptedByBastion() {
        sent.set(false)
    }

    /** Decided when the passwords are read, not when they are asked for. */
    override fun loadPasswords(session: SessionContext?): Iterable<String> = Iterable {
        object : Iterator<String> {
            private var handedOut = false

            override fun hasNext(): Boolean = !handedOut && !sent.get()

            override fun next(): String {
                if (!hasNext()) throw NoSuchElementException()
                handedOut = true
                return password
            }
        }
    }

    /** Never prints the password. */
    override fun toString(): String = "SshSessionPassword(sent=${sent.get()})"
}

/**
 * The `keyboard-interactive` method of the library, which also tells the [SshSessionPassword] of
 * its session when it answers a password prompt with the password, and when the bastion accepts
 * that as one of several methods. `useCurrentPassword` and `signalAuthMethodFailure` are overrides:
 * when a library upgrade renames them or changes their parameters, this file stops compiling.
 */
private class PasswordOnceKeyboardInteractive : UserAuthKeyboardInteractive() {
    override fun useCurrentPassword(
        session: ClientSession,
        password: String?,
        name: String?,
        instruction: String?,
        lang: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?,
    ): Boolean {
        val used: Boolean =
            super.useCurrentPassword(session, password, name, instruction, lang, prompt, echo)
        if (used) {
            (session.passwordIdentityProvider as? SshSessionPassword)?.sentByKeyboardInteractive()
        }
        return used
    }

    override fun signalAuthMethodFailure(
        session: ClientSession,
        service: String?,
        partial: Boolean,
        serverMethods: List<String>?,
        buffer: Buffer?,
    ) {
        if (partial) {
            (session.passwordIdentityProvider as? SshSessionPassword)?.acceptedByBastion()
        }
        super.signalAuthMethodFailure(session, service, partial, serverMethods, buffer)
    }
}

private object PasswordOnceKeyboardInteractiveFactory : UserAuthKeyboardInteractiveFactory() {
    override fun createUserAuth(session: ClientSession): UserAuthKeyboardInteractive =
        PasswordOnceKeyboardInteractive()
}

/**
 * The authentication methods of the client: the library's, by name and order, with its
 * `keyboard-interactive` method replaced by one that reports to [SshSessionPassword].
 */
internal fun sshUserAuthFactories(): List<UserAuthFactory> =
    SshClient.DEFAULT_USER_AUTH_FACTORIES.map {
        if (it.name == UserAuthKeyboardInteractiveFactory.NAME) {
            PasswordOnceKeyboardInteractiveFactory
        } else {
            it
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
 *
 * Keep-alive: the global keep-alive request is sent with "want reply", and the client closes a
 * session once the requests of about [silentAfter] in a row got no reply, which is how a peer that
 * went away without closing the connection is noticed. Any reply counts, also the "request failed"
 * with which OpenSSH and other servers answer a request they do not know; this is the mechanism of
 * `ServerAliveInterval` and `ServerAliveCountMax` of OpenSSH. Requests are not counted during a key
 * exchange. Nothing is detected when the global heartbeat interval or [silentAfter] is zero.
 *
 * Forwarded sockets have no write timeout: a connection through the tunnel stays open while the
 * connector does not read it, see [NoWriteTimeoutMinaServiceFactoryFactory].
 */
internal fun createClient(
    connectionOptions: SshConnectionOptions,
    silentAfter: Duration,
): SshClient {
    val client: SshClient = SshClient.setUpDefaultClient()
    // No write timeout on forwarded sockets; see NoWriteTimeoutMinaServiceFactoryFactory.
    client.ioServiceFactoryFactory = NoWriteTimeoutMinaServiceFactoryFactory()
    client.hostConfigEntryResolver = HostConfigEntryResolver.EMPTY
    client.keyIdentityProvider = KeyIdentityProvider.EMPTY_KEYS_PROVIDER
    client.userAuthFactories = sshUserAuthFactories()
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
    val keepAliveInterval: Duration = connectionOptions.globalHeartbeatInterval.toJavaDuration()
    CoreModuleProperties.HEARTBEAT_INTERVAL[client] = keepAliveInterval
    if (keepAliveInterval > Duration.ZERO && silentAfter > Duration.ZERO) {
        CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX[client] =
            unansweredKeepAlivesAllowed(keepAliveInterval, silentAfter)
    }
    // How long stop() waits for the client to close; the library default is one minute.
    CoreModuleProperties.STOP_WAIT_TIME[client] = closeTimeout
    return client
}

/**
 * How many keep-alive requests in a row may stay unanswered: as many as are sent in [silentAfter],
 * and never fewer than 3, so that a long interval does not make one late reply end the session.
 */
internal fun unansweredKeepAlivesAllowed(interval: Duration, silentAfter: Duration): Int {
    val count: Long = (silentAfter.toMillis() + interval.toMillis() - 1) / interval.toMillis()
    return count.coerceIn(3, Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Apache MINA I/O for the SSH client, with no write timeout on the sockets that local port
 * forwarding accepts.
 *
 * By default, MINA closes a socket once a pending write has made no progress for 60 seconds. The
 * tunnel writes the database's responses to a forwarded socket that the JDBC driver reads, so the
 * forward would close whenever the connector stops reading for a minute, for instance while the
 * destination is busy, and the driver would report an EOF. A direct connection has no such limit,
 * and the database's own timeouts still apply through the tunnel. The connection to the SSH server
 * is not an accepted socket and keeps MINA's defaults.
 */
private class NoWriteTimeoutMinaServiceFactoryFactory : MinaServiceFactoryFactory() {
    override fun create(manager: FactoryManager): IoServiceFactory =
        object : MinaServiceFactory(manager, newExecutor()) {
            override fun createAcceptor(handler: IoHandler): IoAcceptor =
                super.createAcceptor(NoWriteTimeoutIoHandler(handler))
        }
}

/** Turns off the write timeout of each accepted MINA session before [delegate] sees it. */
private class NoWriteTimeoutIoHandler(private val delegate: IoHandler) : IoHandler by delegate {
    override fun sessionCreated(session: IoSession) {
        // MINA treats 0 as no timeout.
        (session as? MinaSession)?.session?.config?.writeTimeout = 0
        delegate.sessionCreated(session)
    }
}
