/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.SshTunnelConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.util.net.SshdSocketAddress

private val log = KotlinLogging.logger {}

/**
 * The host and port that a database client connects to: the local end of the SSH tunnel when there
 * is one, the database itself otherwise.
 */
data class SshTunnelEndpoint(
    val host: String,
    val port: Int,
) {
    /** `host:port`. */
    override fun toString(): String = "$host:$port"
}

/**
 * The one owner of the SSH tunnel of a configuration: it opens the tunnel, hands out its local
 * endpoint, re-establishes it when the SSH session is lost, and closes it.
 *
 * This is how a connector gets the endpoint to connect to, whether it has a tunnel or not:
 * ```
 * val endpoint: SshTunnelEndpoint =
 *     SshTunnelManager.of(host, port, tunnelMethod).endpoint()
 * val jdbcUrl = "jdbc:postgresql://${endpoint.host}:${endpoint.port}/$database"
 * ```
 *
 * A source hands in its configuration: `SshTunnelManager.of(sourceConfiguration)`.
 *
 * **One manager, one SSH session.** [of] returns the same manager for equal arguments (database
 * host and port, tunnel method, connection options) anywhere in the process, with or without
 * dependency injection. Everything that asks for the same tunnel therefore shares ONE SSH session.
 * A connector does not keep the manager in a field or a bean for this to hold, although it may.
 *
 * **Lifecycle.**
 * - Nothing is opened until [endpoint] is called for the first time. The first call opens the
 *   tunnel, in one attempt: a failure is thrown to the caller and leaves nothing behind (no started
 *   SSH client, no thread, no bound port); the next call tries again.
 * - The local endpoint never changes afterwards. Connection pools and CDC engines keep the address
 *   they were given once, so a tunnel that is re-established listens on the SAME loopback port.
 * - When the SSH session is lost (the bastion restarts, the network drops, the server ends an idle
 *   session), the tunnel is re-established in the background as soon as the client notices, and
 *   [endpoint] does the same when it finds the session closed. A reconnect verifies the identity of
 *   the bastion with the same trust settings as the first connection, so a bastion whose host key
 *   is no longer trusted is refused with the same config error, and it uses the keys that were
 *   parsed for the first connection. Network failures are retried a bounded number of times with
 *   growing pauses; then a [TransientErrorException] says that the bastion stayed away. A refused
 *   host key or login is not retried. When the local port cannot be bound again because something
 *   else took it, a [TransientErrorException] says so: the tunnel never moves to another port.
 * - [close] ends the SSH session, stops the client and frees the port. Managers that are still open
 *   when the process exits are closed by a JVM shutdown hook; a connector does not have to close
 *   them. A closed manager is finished: [endpoint] throws [IllegalStateException], and [of] hands
 *   out a new manager for the same arguments.
 * - Without a tunnel ([SshNoTunnelMethod] or null) the manager hands out the database host and port
 *   as they are and owns nothing; [close] does nothing.
 *
 * **Threading.** Every member is safe to call from any thread. Concurrent callers of [endpoint]
 * wait for the one attempt that is under way and share its outcome, success or failure. [close] may
 * be called while another thread is inside [endpoint]: it ends the attempt, and that caller gets an
 * [IllegalStateException].
 *
 * **Logging.** With no trusted host key configured, the "identity of the SSH bastion is not
 * verified" warning is logged once per manager, not per caller and not per reconnect, unless the
 * bastion later presents a different key. [toString] and the log lines of this class name hosts and
 * ports only.
 */
class SshTunnelManager
internal constructor(
    private val key: SshTunnelKey,
    /** The registry that handed this manager out, to leave on [close]. */
    private val registry: SshTunnelRegistry?,
    private val reconnectPolicy: SshTunnelReconnectPolicy = SshTunnelReconnectPolicy.DEFAULT,
    /** Sees every SSH client this manager starts; tests assert on what becomes of them. */
    private val clientObserver: (SshClient) -> Unit = {},
) : AutoCloseable {
    private val bastionMethod: SshBastionTunnelMethod? = key.method as? SshBastionTunnelMethod
    private val remote = SshdSocketAddress(key.remoteHost, key.remotePort)

    /** Serializes opening, re-establishing and closing the tunnel. */
    private val lock = ReentrantLock()
    private val closed = AtomicBoolean()

    /** Released by [close]; ends the pause between two reconnect attempts. */
    private val closeSignal = CountDownLatch(1)
    private val unverifiedWarnings = SshUnverifiedHostKeyWarnings()

    /** Parsed trust settings and private key; made once, by the first [endpoint] call. */
    private var connector: SshTunnelConnector? = null

    /** The connection that carries the tunnel; null before the first one and after a lost one. */
    @Volatile private var connection: SshTunnelConnection? = null

    /** Set by the first successful connection and never changed. */
    @Volatile private var localEndpoint: SshTunnelEndpoint? = null

    /** The client of a connection attempt that is under way, for [close] to stop. */
    @Volatile private var connecting: SshClient? = null

    /** Number of failed attempts to open or re-establish, and the failure of the latest one. */
    private val failures = AtomicLong()
    private var lastFailure: Exception? = null

    /** Connections in a row that were lost before [SshTunnelReconnectPolicy.stableAfter]. */
    private var shortLivedConnections: Int = 0

    /** True when the configuration has an SSH tunnel; false when [endpoint] is the database. */
    val isTunnelled: Boolean
        get() = bastionMethod != null

    /** True once [close] was called on a manager that has a tunnel. */
    val isClosed: Boolean
        get() = closed.get()

    /**
     * Returns the endpoint to connect to. With a tunnel, the first call opens it and every call
     * checks that its SSH session is still open, re-establishing it on the same local port when it
     * is not; the call returns when the tunnel is usable.
     *
     * @throws ConfigErrorException when the tunnel settings are wrong: the bastion's identity is
     *   not trusted, the login is refused, a key cannot be read, the first connection timed out
     * @throws TransientErrorException when a lost tunnel cannot be re-established: the bastion
     *   stayed away, or the local port was taken by something else
     * @throws IllegalStateException when the manager is closed
     */
    fun endpoint(): SshTunnelEndpoint {
        val method: SshBastionTunnelMethod =
            bastionMethod ?: return SshTunnelEndpoint(key.remoteHost, key.remotePort)
        val failuresSeen: Long = failures.get()
        lock.withLock {
            checkNotClosed()
            val endpoint: SshTunnelEndpoint? = localEndpoint
            if (endpoint != null && connection?.isOpen == true) {
                return endpoint
            }
            if (failures.get() != failuresSeen) {
                // Another caller tried while this one waited for the lock, and failed. Trying
                // again at once would make every waiting caller repeat the same attempts in turn.
                throw checkNotNull(lastFailure)
            }
            return attempt {
                if (endpoint == null) open(method) else reestablish(endpoint).let { endpoint }
            }
        }
    }

    /**
     * Ends the SSH session, stops the SSH client and frees the local port. An attempt to open or
     * re-establish the tunnel that is under way is ended. Calling it twice is harmless.
     */
    override fun close() {
        if (bastionMethod == null || !closed.compareAndSet(false, true)) {
            return
        }
        registry?.remove(key, this)
        closeSignal.countDown()
        // Ends a connection attempt that holds the lock, instead of waiting for its timeout.
        connecting?.let { stopQuietly(it) }
        lock.withLock { dropConnection() }
    }

    /** Hosts and ports only. */
    override fun toString(): String =
        "SshTunnelManager($key, local=${localEndpoint ?: "not open"}, closed=$isClosed)"

    private fun <T> attempt(block: () -> T): T =
        try {
            block()
        } catch (e: Exception) {
            lastFailure = e
            failures.incrementAndGet()
            throw e
        }

    private fun open(method: SshBastionTunnelMethod): SshTunnelEndpoint {
        val connector: SshTunnelConnector =
            this.connector
                ?: SshTunnelConnector(
                        remote,
                        method,
                        key.options,
                        method.trustSettings(),
                        unverifiedWarnings,
                    )
                    .also { this.connector = it }
        val opened: SshTunnelConnection = connect(connector, localPort = 0)
        val endpoint =
            SshTunnelEndpoint(
                // The name that the callers of TunnelSession.address.hostName always got.
                host = opened.localAddress.toInetSocketAddress().hostName,
                port = opened.localAddress.port,
            )
        localEndpoint = endpoint
        adopt(opened)
        return endpoint
    }

    /** Call with the lock held. Returns when the tunnel listens on [endpoint] again. */
    private fun reestablish(endpoint: SshTunnelEndpoint) {
        val connector: SshTunnelConnector = checkNotNull(connector)
        val bastion: String = connector.bastionAddress
        // Stopping the client of the lost connection is what frees the local port.
        dropConnection()
        val startedAt: Long = System.nanoTime()
        var lastFailure: Exception? = null
        for (attempt in 1..reconnectPolicy.maxAttempts) {
            val pause: Duration = reconnectPolicy.pauseBefore(attempt)
            if (!pause.isZero && closeSignal.await(pause.toMillis(), TimeUnit.MILLISECONDS)) {
                break
            }
            checkNotClosed()
            try {
                adopt(connect(connector, endpoint.port))
                log.info {
                    "The SSH tunnel through the bastion $bastion is re-established on " +
                        "$endpoint (attempt $attempt of ${reconnectPolicy.maxAttempts})."
                }
                return
            } catch (e: SshTunnelLocalPortUnavailableException) {
                throw TransientErrorException(
                    "The SSH tunnel through the bastion $bastion was lost, and it cannot be " +
                        "re-established on its local port ${endpoint.port}: the port is now in " +
                        "use by something else. The database connections of this run point at " +
                        "that port, so the tunnel does not move to another one. Run the sync " +
                        "again.",
                    e,
                )
            } catch (e: Exception) {
                if (isClosed || !isTransientSshTunnelFailure(e)) {
                    throw e
                }
                lastFailure = e
                log.warn {
                    "Attempt $attempt of ${reconnectPolicy.maxAttempts} to re-establish the " +
                        "SSH tunnel through the bastion $bastion failed: ${describeFailure(e)}"
                }
            }
        }
        checkNotClosed()
        val seconds: Long = Duration.ofNanos(System.nanoTime() - startedAt).toSeconds()
        throw TransientErrorException(
            "The SSH tunnel through the bastion $bastion was lost and could not be " +
                "re-established: ${reconnectPolicy.maxAttempts} attempts in $seconds seconds " +
                "failed. The bastion is down or cannot be reached. Last failure: " +
                describeFailure(checkNotNull(lastFailure)),
            lastFailure,
        )
    }

    /** One connection attempt that [close] can end from another thread. */
    private fun connect(connector: SshTunnelConnector, localPort: Int): SshTunnelConnection {
        try {
            val opened: SshTunnelConnection =
                connector.connect(localPort) { client ->
                    connecting = client
                    clientObserver(client)
                    // close() either saw the client above and stops it, or is seen here.
                    checkNotClosed()
                }
            if (isClosed) {
                opened.close()
            }
            checkNotClosed()
            return opened
        } catch (e: Exception) {
            if (isClosed && e !is SshTunnelClosedException) {
                throw SshTunnelClosedException(this).apply { addSuppressed(e) }
            }
            throw e
        } finally {
            connecting = null
        }
    }

    private fun adopt(opened: SshTunnelConnection) {
        connection = opened
        opened.onClosed { onConnectionLost(opened) }
    }

    /** Runs on a thread of the SSH client when the session of [lost] is closed: must not block. */
    private fun onConnectionLost(lost: SshTunnelConnection) {
        if (isClosed || connection !== lost) {
            // Closed by this manager.
            return
        }
        val reconnector =
            Thread(
                { reestablishInBackground(lost) },
                "ssh-tunnel-reconnect",
            )
        reconnector.isDaemon = true
        reconnector.start()
    }

    private fun reestablishInBackground(lost: SshTunnelConnection) {
        val endpoint: SshTunnelEndpoint = checkNotNull(localEndpoint)
        try {
            lock.withLock {
                if (isClosed || connection !== lost) {
                    // Closed, or a caller of endpoint() was faster.
                    return
                }
                log.warn {
                    "The SSH session of the tunnel through the bastion " +
                        "${connector?.bastionAddress} was closed. Re-establishing the tunnel " +
                        "on $endpoint."
                }
                val lifetime: Duration = Duration.ofNanos(System.nanoTime() - lost.openedAtNanos)
                shortLivedConnections =
                    if (lifetime < reconnectPolicy.stableAfter) shortLivedConnections + 1 else 0
                if (shortLivedConnections > reconnectPolicy.maxAttempts) {
                    // A bastion that takes the login and then ends the session, over and over.
                    dropConnection()
                    log.warn {
                        "The SSH tunnel on $endpoint keeps losing its SSH session right after " +
                            "it is re-established. It is not re-established again until the " +
                            "tunnel endpoint is requested."
                    }
                    return
                }
                val pause: Duration = reconnectPolicy.pauseBefore(shortLivedConnections)
                if (!pause.isZero && closeSignal.await(pause.toMillis(), TimeUnit.MILLISECONDS)) {
                    return
                }
                attempt { reestablish(endpoint) }
            }
        } catch (e: Exception) {
            if (!isClosed) {
                log.warn {
                    "The SSH tunnel on $endpoint is down; the next request for the tunnel " +
                        "endpoint tries to re-establish it. Reason: ${describeFailure(e)}"
                }
            }
        }
    }

    /** Call with the lock held. */
    private fun dropConnection() {
        val dropped: SshTunnelConnection = connection ?: return
        connection = null
        try {
            dropped.close()
        } catch (e: Exception) {
            log.warn { "The SSH client did not stop cleanly: ${describeFailure(e)}" }
        }
    }

    private fun stopQuietly(client: SshClient) {
        try {
            client.stop()
        } catch (e: Exception) {
            log.debug { "The SSH client did not stop cleanly: ${e.javaClass.name}." }
        }
    }

    private fun checkNotClosed() {
        if (isClosed) {
            throw SshTunnelClosedException(this)
        }
    }

    companion object {
        /** Every manager of the process; closed by its JVM shutdown hook. */
        internal val processRegistry = SshTunnelRegistry(installShutdownHook = true)

        /**
         * Returns the manager for the tunnel of [configuration], creating it on first use. The
         * database host is taken without surrounding white space.
         */
        @JvmStatic
        fun of(configuration: SshTunnelConfiguration): SshTunnelManager =
            of(
                configuration.realHost.trim(),
                configuration.realPort,
                configuration.sshTunnel,
                configuration.sshConnectionOptions,
            )

        /**
         * Returns the manager for the tunnel to the database at [host] and [port], creating it on
         * first use. Equal arguments return the same manager until it is closed.
         *
         * @param sshTunnel the `tunnel_method` of the configuration; [SshNoTunnelMethod] or null
         *   for a direct connection
         * @param connectionOptions the keep-alive settings; a connector that has none to pass gets
         *   [SshConnectionOptions.DEFAULT], which is also what a source configuration without the
         *   additional parameters gets
         */
        @JvmStatic
        @JvmOverloads
        fun of(
            host: String,
            port: Int,
            sshTunnel: SshTunnelMethodConfiguration?,
            connectionOptions: SshConnectionOptions = SshConnectionOptions.DEFAULT,
        ): SshTunnelManager =
            processRegistry.get(
                SshTunnelKey(host, port, sshTunnel ?: SshNoTunnelMethod, connectionOptions),
            )

        /**
         * Closes every open manager of the process. The JVM shutdown hook does this when the
         * connector exits; tests and programs that embed a connector may call it earlier.
         */
        @JvmStatic
        fun closeAll() {
            processRegistry.closeAll()
        }
    }
}

/** What [SshTunnelManager.endpoint] throws once the manager is closed. */
internal class SshTunnelClosedException(manager: SshTunnelManager) :
    IllegalStateException("The SSH tunnel manager is closed: $manager")

/**
 * What makes two requests share a tunnel: the database endpoint, the tunnel method with all of its
 * settings, and the connection options.
 */
internal data class SshTunnelKey(
    val remoteHost: String,
    val remotePort: Int,
    val method: SshTunnelMethodConfiguration,
    val options: SshConnectionOptions,
) {
    /** Hosts and ports only: [method] holds the password or the private key. */
    override fun toString(): String {
        val tunnel: String =
            when (method) {
                is SshBastionTunnelMethod -> "bastion=${method.host.trim()}:${method.port}"
                SshNoTunnelMethod -> "no tunnel"
            }
        return "remote=$remoteHost:$remotePort, $tunnel"
    }
}

/**
 * How a lost tunnel is re-established: at most [maxAttempts] connection attempts, the first one at
 * once, then with a pause that starts at [initialPause] and doubles up to [maxPause]. With the
 * defaults the pauses add up to 31 seconds; an attempt itself ends at once when the bastion refuses
 * the connection and after 15 seconds when nothing answers, so a bastion that stays away is
 * reported after 31 seconds to two minutes.
 */
internal data class SshTunnelReconnectPolicy(
    val maxAttempts: Int = 6,
    val initialPause: Duration = Duration.ofSeconds(1),
    val maxPause: Duration = Duration.ofSeconds(16),
    /**
     * A connection that is lost sooner than this after it was established counts as short-lived:
     * the background reconnect pauses before it follows one, and stops after [maxAttempts] of them
     * in a row.
     */
    val stableAfter: Duration = Duration.ofSeconds(30),
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
    }

    /** The pause before attempt number [attempt], which counts from 1: none before the first. */
    fun pauseBefore(attempt: Int): Duration {
        if (attempt <= 1) return Duration.ZERO
        var pause: Duration = initialPause
        repeat(attempt - 2) { if (pause < maxPause) pause = pause.multipliedBy(2) }
        return minOf(pause, maxPause)
    }

    companion object {
        val DEFAULT = SshTunnelReconnectPolicy()
    }
}

/**
 * The managers of a process, by [SshTunnelKey]. [SshTunnelManager.of] uses the one registry of the
 * process, whose JVM shutdown hook closes every manager that is still open when the process exits.
 * Safe to use from any thread.
 */
internal class SshTunnelRegistry(
    private val installShutdownHook: Boolean = false,
    private val reconnectPolicy: SshTunnelReconnectPolicy = SshTunnelReconnectPolicy.DEFAULT,
    private val clientObserver: (SshClient) -> Unit = {},
) {
    private val managers = ConcurrentHashMap<SshTunnelKey, SshTunnelManager>()
    private val shutdownHookInstalled = AtomicBoolean()

    /**
     * What runs when the JVM shuts down. A connector process ends with `exitProcess`, which runs
     * the shutdown hooks and waits for them, so the time this takes is bounded: the managers are
     * closed on a helper thread that is given [SHUTDOWN_LIMIT].
     */
    val shutdownHook =
        Thread(
            {
                val closer = Thread({ closeAll() }, "ssh-tunnel-close")
                closer.isDaemon = true
                closer.start()
                closer.join(SHUTDOWN_LIMIT.toMillis())
            },
            "ssh-tunnel-shutdown",
        )

    /** Number of managers that own a tunnel and are not closed. */
    val size: Int
        get() = managers.size

    fun get(key: SshTunnelKey): SshTunnelManager {
        if (key.method !is SshBastionTunnelMethod) {
            // Nothing to share and nothing to close.
            return SshTunnelManager(key, registry = null)
        }
        while (true) {
            val manager: SshTunnelManager =
                managers.computeIfAbsent(key) {
                    ensureShutdownHook()
                    SshTunnelManager(it, this, reconnectPolicy, clientObserver)
                }
            if (!manager.isClosed) {
                return manager
            }
            // Closed between the lookup and here; close() removes it as well.
            managers.remove(key, manager)
        }
    }

    fun remove(key: SshTunnelKey, manager: SshTunnelManager) {
        managers.remove(key, manager)
    }

    /** Closes every manager. One that fails to close does not keep the others open. */
    fun closeAll() {
        for (manager in managers.values.toList()) {
            try {
                manager.close()
            } catch (e: Exception) {
                log.warn { "An SSH tunnel was not closed cleanly: ${e.javaClass.name}." }
            }
        }
    }

    private fun ensureShutdownHook() {
        if (!installShutdownHook || !shutdownHookInstalled.compareAndSet(false, true)) {
            return
        }
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook)
        } catch (_: IllegalStateException) {
            // The JVM is shutting down already.
        }
    }

    companion object {
        val SHUTDOWN_LIMIT: Duration = Duration.ofSeconds(10)
    }
}

/** The most specific cause of [e] in a few words, for a log line or a message. */
private fun describeFailure(e: Throwable): String {
    if (e is ConfigErrorException) return e.message.orEmpty()
    val root: Throwable = generateSequence(e) { it.cause }.last()
    return "${root.javaClass.simpleName}: ${root.message}"
}
