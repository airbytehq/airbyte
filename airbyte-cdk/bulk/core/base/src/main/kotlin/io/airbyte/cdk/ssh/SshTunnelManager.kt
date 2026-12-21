/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.SshTunnelConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.Condition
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
    /**
     * `host:port`, which is a valid authority of a URL: an IPv6 address is put in brackets
     * (`[::1]:5439`), and a host that already has them is left as it is.
     */
    override fun toString(): String =
        if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
}

/**
 * The one owner of the SSH tunnel of a configuration: it opens the tunnel, hands out its local
 * endpoint, re-establishes it when the SSH session is lost, and closes it.
 *
 * **For connector authors.** This is how a connector gets the endpoint to connect to, whether its
 * configuration has a tunnel or not:
 * ```
 * // A destination: the database host and port, and the tunnel_method of the configuration.
 * val endpoint: SshTunnelEndpoint = SshTunnelManager.of(host, port, tunnelMethod).endpoint()
 * val jdbcUrl = "jdbc:postgresql://${endpoint.host}:${endpoint.port}/$database"
 * // A source: its configuration.
 * val endpoint: SshTunnelEndpoint = SshTunnelManager.of(sourceConfiguration).endpoint()
 * ```
 * - ONE call is enough to learn the address: the endpoint of a tunnel never changes. A lost SSH
 *   session is re-established in the background on the SAME loopback port, without anybody asking.
 * - A re-established tunnel carries NEW connections only. Every connection that was open through
 *   the tunnel when the SSH session was lost has ended, and is not carried over.
 * - What goes on after a loss: everything that opens a new connection. A connection pool replaces
 *   the connections that ended, and a connector that was between two queries opens a connection for
 *   the next one.
 * - What fails: a statement that is running, and a replication stream that is being read, when the
 *   session is lost. The driver reports that its connection ended (a reset, an end of stream, an
 *   I/O error), and the query or the change data capture read fails with that error. The change
 *   data capture engines do not connect again, by design: the sync fails, and the next sync resumes
 *   from the saved state.
 * - A connector classifies that driver error as transient (a [TransientErrorException], or a
 *   transient rule of its exception classifier): trying the sync again is what resolves it.
 * - While the tunnel is being re-established, nothing listens on the local port: a pool or a driver
 *   that connects then gets "connection refused". With a bastion that is reachable this lasts well
 *   under a second; otherwise it lasts until the bastion is back. A loss that the network does not
 *   report (no FIN, no RST) is noticed after about 30 seconds.
 * - The reason why a tunnel is down (the bastion cannot be reached, its host key changed, the local
 *   port was taken) is in the exception of [endpoint], and in the log. A database driver only sees
 *   the refused connection. A connector that wants to report the reason calls [endpoint] again
 *   where it handles a failed database connection, and reports what it throws.
 * - Every [ConfigErrorException] and [TransientErrorException] of the tunnel is an
 *   [SshTunnelError]. The CDK classifies those itself, ahead of the exception classifiers of the
 *   connector, see [SshTunnelExceptionClassifier]: a connector needs no rule for them.
 * - Connectors never close the manager. Tunnels are closed when the process exits.
 *
 * **One manager, one SSH session.** [of] returns the same manager for equal arguments (database
 * host and port, tunnel method, connection options) anywhere in the process, with or without
 * dependency injection. Everything that asks for the same tunnel therefore shares ONE SSH session.
 * A connector does not keep the manager in a field or a bean for this to hold, although it may.
 *
 * **Lifecycle.**
 * - Nothing is opened until [endpoint] is called for the first time. The first call opens the
 *   tunnel, in one attempt of at most about 30 seconds: a failure is thrown to the caller and
 *   leaves nothing behind (no started SSH client, no thread, no bound port, and the manager leaves
 *   the registry, so that the key or password of a tunnel that never opened is not kept). The next
 *   call tries again; after a refused host key or a refused login it does so only once
 *   [SshTunnelReconnectPolicy.failureCooldown] (30 seconds) is over, and until then the same error
 *   is thrown without contacting the bastion. A jump server that cannot be reached (connection
 *   refused, a host name that does not resolve, a connection that is reset or closed before the
 *   login is over) is a [TransientErrorException] whose message names its host and port and begins
 *   with [SSH_JUMP_SERVER_UNREACHABLE_MESSAGE_PREFIX]; it is not remembered, and the next call
 *   dials again.
 * - When the SSH session is lost (the bastion restarts, the connection is reset, the server ends
 *   the session, or the bastion stops answering the keep-alive requests), the manager re-connects
 *   in the background: at once, then with pauses of 1, 2, 4, 8 and 16 seconds, then every 16
 *   seconds for as long as it takes, until the tunnel is back or the manager is closed. Every
 *   reconnect verifies the identity of the bastion with the same trust settings as the first
 *   connection and uses the keys that were parsed for it.
 * - A session that is lost within [SshTunnelReconnectPolicy.stableAfter] (30 seconds) of being
 *   established counts as short-lived. From the second short-lived session in a row, the first
 *   attempt waits as well, for 1, 2, 4, 8 and then 16 seconds: a bastion that takes the login and
 *   then ends the session is not dialled in a tight loop.
 * - Failures of a reconnect: an unreachable bastion, a timeout, a login that is refused (the same
 *   login worked for the first connection; it is repeated every 16 seconds only) and a local port
 *   that something else holds (the tunnel never moves to another port) are repeated. A bastion
 *   whose host key or host certificate is not trusted is not: the background reconnect stops, and
 *   the config error is thrown by [endpoint], which tries once more per cool-down.
 * - A caller of [endpoint] that finds the tunnel lost waits for it for at most
 *   [SshTunnelReconnectPolicy.callerWait] (60 seconds) and then gets a [TransientErrorException]
 *   with the latest reason; the reconnect goes on in the background.
 * - [close] ends the SSH session, stops the client and frees the port. Managers that are still open
 *   when the process exits are closed by a JVM shutdown hook. A closed manager is finished:
 *   [endpoint] throws [IllegalStateException], and [of] hands out a new manager for the same
 *   arguments. Once the process is exiting, [of] and [endpoint] throw [IllegalStateException]
 *   instead of opening a tunnel.
 * - Without a tunnel ([SshNoTunnelMethod] or null) the manager hands out the database host and port
 *   as they are and owns nothing; [close] does nothing.
 *
 * **Threading.** Every member is safe to call from any thread. Concurrent callers of [endpoint]
 * wait for the one attempt that is under way and share its outcome, success or failure. The wait is
 * bounded as described above and can be interrupted; an interrupted or closed caller does not
 * become the outcome of the others. [close] may be called while another thread is inside
 * [endpoint]: it ends the attempt, and that caller gets an [IllegalStateException].
 *
 * **Logging.** With no trusted host key configured, the "identity of the SSH bastion is not
 * verified" warning is logged once per manager, not per caller and not per reconnect, unless the
 * bastion later presents a different key. [toString] and the log lines of this class name hosts and
 * ports only.
 *
 * A lost tunnel is re-established first and logged afterwards. A connector logs to its standard
 * output, and a log call does not return while nobody reads that output; a tunnel that waited for
 * one would stay down for as long. The lines about the loss, about what the first attempt did and
 * about its outcome are therefore written when that attempt is over, in that order, and they carry
 * the time at which they are written. Later attempts log as they go: each comes after a pause and
 * after the line about the attempt before it. The lock of the manager is not held while a log call
 * is made, so a caller of [endpoint] never waits for one. The SSH library logs its own warnings on
 * its own threads as they happen; they are not held back. The log configuration of the CDK,
 * `log4j2.xml`, has an appender of its own for the loggers of that library, `org.apache.sshd` and
 * `org.apache.mina`: a thread of the appender writes their lines, so that a thread of the library
 * that closes a failed session does not wait for the standard output. While the output is not read,
 * the lines wait, and those beyond 4096 are dropped.
 */
class SshTunnelManager
internal constructor(
    private val key: SshTunnelKey,
    /** The registry that handed this manager out, to leave on [close]. */
    private val registry: SshTunnelRegistry?,
    private val policy: SshTunnelReconnectPolicy = SshTunnelReconnectPolicy.DEFAULT,
    /** Sees every SSH client this manager starts; tests assert on what becomes of them. */
    private val clientObserver: (SshClient) -> Unit = {},
) : AutoCloseable {
    private val bastionMethod: SshBastionTunnelMethod? = key.method as? SshBastionTunnelMethod
    private val remote = SshdSocketAddress(key.remoteHost, key.remotePort)

    /**
     * Guards the fields below. It is never held while something is sent to the bastion, so that
     * waiting for it is short; who waits for a connection waits on [changed].
     */
    private val lock = ReentrantLock()

    /** Signalled when a connection attempt ended, either way, and when the manager is closed. */
    private val changed: Condition = lock.newCondition()
    private val closed = AtomicBoolean()

    /** Released by [close]; ends the pause between two reconnect attempts. */
    private val closeSignal = CountDownLatch(1)
    private val unverifiedWarnings = SshUnverifiedHostKeyWarnings()

    /** Parsed trust settings and private key; made once, by the first [endpoint] call. */
    private var connector: SshTunnelConnector? = null

    /** The connection that carries the tunnel, open or just lost; null while there is none. */
    @Volatile private var connection: SshTunnelConnection? = null

    /** Set by the first successful connection and never changed. */
    @Volatile private var localEndpoint: SshTunnelEndpoint? = null

    /** The client of a connection attempt that is under way, for [close] to stop. */
    @Volatile private var connecting: SshClient? = null

    /** True while a caller of [endpoint] makes the first connection. */
    private var opening: Boolean = false

    /** Failed first connections, and the failure of the latest: what waiting callers rethrow. */
    private var openFailures: Long = 0
    private var lastOpenFailure: Throwable? = null

    /** The background thread that re-establishes the tunnel; null when none is at work. */
    private var reconnector: Thread? = null

    /** What is known about the loss that [reconnector] works on. */
    private var outage: Outage? = null

    /** A reconnect failure that is not repeated in the background, and when it happened. */
    private var refusal: RememberedFailure? = null

    /** Connections in a row that were lost before [SshTunnelReconnectPolicy.stableAfter]. */
    private var shortLivedConnections: Int = 0

    /** True when the configuration has an SSH tunnel; false when [endpoint] is the database. */
    val isTunnelled: Boolean
        get() = bastionMethod != null

    /** True once [close] was called on a manager that has a tunnel. */
    val isClosed: Boolean
        get() = closed.get()

    /**
     * Returns the endpoint to connect to. Without a tunnel that is the database, and nothing else
     * happens. With a tunnel:
     * - the first call opens it, in one attempt of at most about 30 seconds (15 to connect, 15 for
     *   the key exchange and the login) once the name of the bastion is resolved, which is as slow
     *   as the resolver of the machine;
     * - later calls return at once while the SSH session is open;
     * - a call that finds the session lost waits until the background reconnect has brought the
     *   tunnel back on the same local port, for at most 60 seconds.
     *
     * The returned endpoint is the same for the life of the manager, so a caller that keeps it does
     * not have to call again to learn the address. A tunnel that is re-established carries new
     * connections only: a connection that was open through it when the SSH session was lost has
     * ended, and a statement or a replication stream that was running on it fails in the driver;
     * see the class documentation. Calling again is how a connector learns WHY a tunnel is down:
     * see the exceptions.
     *
     * @throws ConfigErrorException when the tunnel settings are wrong: the bastion's identity is
     *   not trusted (first connection or reconnect), the login is refused or the connection timed
     *   out (first connection), a key cannot be read
     * @throws TransientErrorException when the jump server cannot be reached for the first
     *   connection, with a message that begins with [SSH_JUMP_SERVER_UNREACHABLE_MESSAGE_PREFIX];
     *   and when a lost tunnel is not back within the wait: the bastion stays away or refuses the
     *   login, or the local port is held by something else. That message names the latest reason,
     *   and the reconnect goes on in the background.
     * @throws IllegalStateException when the manager is closed or the process is exiting
     * @throws InterruptedException when the calling thread is interrupted while it waits
     */
    fun endpoint(): SshTunnelEndpoint {
        val method: SshBastionTunnelMethod =
            bastionMethod ?: return SshTunnelEndpoint(key.remoteHost, key.remotePort)
        val waitUntil: Long = System.nanoTime() + policy.callerWait.toNanos()
        var successor: SshTunnelManager? = null
        lock.lockInterruptibly()
        try {
            val openFailuresSeen: Long = openFailures
            var triedAgain = false
            while (true) {
                checkNotClosed()
                val endpoint: SshTunnelEndpoint? = localEndpoint
                if (endpoint == null) {
                    if (!opening) {
                        // A manager whose first connection failed left the registry. Before it
                        // tries again it goes back in, or defers to the manager that took its
                        // place: there is one tunnel per configuration.
                        val registered: SshTunnelManager? = registry?.attach(key, this)
                        if (registered != null && registered !== this) {
                            successor = registered
                            break
                        }
                        registry?.rememberedFailure(key)?.let {
                            registry.remove(key, this)
                            throw rethrowable(it)
                        }
                        // This caller makes the first connection, below, without the lock.
                        opening = true
                        break
                    }
                    // Another caller is opening the tunnel: its outcome is this caller's as well.
                    changed.await()
                    if (openFailures != openFailuresSeen) {
                        throw rethrowable(checkNotNull(lastOpenFailure))
                    }
                    continue
                }
                if (connection?.isOpen == true) {
                    return endpoint
                }
                refusal?.let {
                    // Thrown without contacting the bastion while it is fresh. After that, this
                    // call has the background reconnect try once more and throws what comes of it.
                    if (triedAgain || it.isFresh(policy.failureCooldown)) {
                        throw rethrowable(it.failure)
                    }
                    refusal = null
                    triedAgain = true
                }
                startReconnector()
                val remaining: Long = waitUntil - System.nanoTime()
                if (remaining <= 0) {
                    throw stillLost(endpoint)
                }
                changed.awaitNanos(remaining)
            }
        } finally {
            lock.unlock()
        }
        return successor?.endpoint() ?: open(method)
    }

    /**
     * Ends the SSH session, stops the SSH client and frees the local port. An attempt to open or
     * re-establish the tunnel that is under way is ended, and so is the background reconnect, for
     * which this waits for at most 5 seconds. A connection that such an attempt established in the
     * meantime is closed as well. Calling it twice is harmless.
     */
    override fun close() {
        if (bastionMethod == null || !closed.compareAndSet(false, true)) {
            return
        }
        registry?.remove(key, this)
        closeSignal.countDown()
        // Ends a connection attempt instead of waiting for its timeout.
        connecting?.let { stopQuietly(it) }
        var worker: Thread? = null
        val dropped: SshTunnelConnection? = lock.withLock {
            changed.signalAll()
            worker = reconnector
            connection.also { connection = null }
        }
        dropped?.let { closeQuietly(it) }
        // The background reconnect stops the client of the attempt it was in. Waiting for it,
        // briefly, means that no client of this manager runs once close() has returned.
        worker?.takeIf { it !== Thread.currentThread() }?.join(RECONNECTOR_JOIN.toMillis())
    }

    /** Hosts and ports only. */
    override fun toString(): String =
        "SshTunnelManager($key, local=${localEndpoint ?: "not open"}, closed=$isClosed)"

    /**
     * Makes the first connection, for the caller that set [opening]. Call without the lock: it is
     * not held while the bastion is contacted.
     */
    private fun open(method: SshBastionTunnelMethod): SshTunnelEndpoint {
        var opened: SshTunnelConnection? = null
        var failure: Throwable? = null
        try {
            val connector: SshTunnelConnector =
                this.connector
                    ?: SshTunnelConnector(
                            remote,
                            method,
                            key.options,
                            method.trustSettings(),
                            unverifiedWarnings,
                            policy.silentAfter,
                            policy.attemptTimeout,
                        )
                        .also { this.connector = it }
            opened = connect(connector, localPort = 0)
        } catch (e: Throwable) {
            failure = e
        }
        var orphan: SshTunnelConnection? = null
        try {
            lock.withLock {
                opening = false
                changed.signalAll()
                if (opened != null && !isClosed) {
                    val endpoint =
                        SshTunnelEndpoint(
                            // The name that the callers of TunnelSession.address.hostName always
                            // got.
                            host = opened.localAddress.toInetSocketAddress().hostName,
                            port = opened.localAddress.port,
                        )
                    localEndpoint = endpoint
                    adopt(opened)
                    return endpoint
                }
                if (opened != null) {
                    // close() ran after the attempt had succeeded and before the connection was
                    // the manager's. close() sets its flag before it takes the lock to drop the
                    // connection, so it found none: the connection is closed below.
                    orphan = opened
                    failure = SshTunnelClosedException(closedMessage())
                }
                // Nothing was opened: the registry does not keep the manager, and with it the key
                // or the password, of a tunnel that may never open. Asked again, the manager goes
                // back.
                registry?.remove(key, this)
                val attempt: SshTunnelAttemptFailure? = failure as? SshTunnelAttemptFailure
                val thrown: Throwable = attempt?.failure ?: checkNotNull(failure)
                if (thrown is Exception && !isClosed && !isInterruption(thrown)) {
                    // The outcome of the callers that waited for this attempt, too.
                    lastOpenFailure = thrown
                    openFailures++
                }
                if (
                    attempt?.kind == SshTunnelFailureKind.HOST_KEY_REFUSED ||
                        attempt?.kind == SshTunnelFailureKind.LOGIN_REFUSED
                ) {
                    registry?.rememberFailure(key, thrown)
                }
                throw thrown
            }
        } finally {
            // Without the lock: closing a connection waits for the bastion.
            orphan?.let { closeQuietly(it) }
        }
    }

    /** Call with the lock held. Starts the background reconnect unless one is at work. */
    private fun startReconnector() {
        if (reconnector != null || isClosed) {
            return
        }
        if (outage == null) {
            outage = Outage()
        }
        val thread = Thread({ reestablish() }, "ssh-tunnel-reconnect")
        thread.isDaemon = true
        reconnector = thread
        thread.start()
    }

    /**
     * The background reconnect: attempts until the tunnel listens on its port again, the manager is
     * closed, or the bastion is refused for its host key.
     *
     * Nothing is logged between the loss and the end of the first attempt. A log call does not
     * return while the standard output of the connector is not read, and until the tunnel is back
     * nothing listens on its local port: the first attempt is made first, and then the loss, what
     * the attempt did and its outcome are logged, in that order. Later attempts come after a pause
     * and after the log line of the attempt before them, and log as they go. The lock is never held
     * while a log call is made.
     */
    private fun reestablish() {
        val endpoint: SshTunnelEndpoint = checkNotNull(localEndpoint)
        val connector: SshTunnelConnector = checkNotNull(connector)
        val bastion: String = connector.bastionAddress
        // Keeps the log lines of the first attempt until reportLoss().
        val firstAttemptLog = SshHeldLog()
        var lost: SshTunnelConnection? = null
        var lossReported = false
        // Call without the lock, once the first attempt is over or will not be made.
        fun reportLoss() {
            if (lost != null && !lossReported) {
                lossReported = true
                log.warn {
                    "The SSH session of the tunnel through the bastion $bastion was lost. " +
                        "Re-establishing the tunnel on $endpoint."
                }
            }
            firstAttemptLog.release()
        }
        try {
            lost = lock.withLock {
                connection.also {
                    connection = null
                    if (it != null) {
                        val lifetime = Duration.ofNanos(System.nanoTime() - it.openedAtNanos)
                        shortLivedConnections =
                            if (lifetime < policy.stableAfter) shortLivedConnections + 1 else 0
                    }
                }
            }
            // Stopping the client of the lost connection is what frees the local port.
            lost?.let { closeQuietly(it, firstAttemptLog) }
            // A bastion that takes the login and then ends the session, over and over, is not
            // dialled in a tight loop: the first attempt waits as well, up to the maximum pause.
            var pause: Duration = policy.pauseBefore(lock.withLock { shortLivedConnections })
            var attempt = 0
            while (true) {
                if (!pause.isZero && closeSignal.await(pause.toMillis(), TimeUnit.MILLISECONDS)) {
                    return
                }
                if (isClosed) {
                    return
                }
                attempt++
                val failure: SshTunnelAttemptFailure =
                    try {
                        val opened: SshTunnelConnection =
                            connect(connector, endpoint.port, firstAttemptLog)
                        val seconds: Long? = lock.withLock {
                            // close() sets the flag before it takes the lock to drop the
                            // connection: a connection that is adopted here is one it drops.
                            if (isClosed) {
                                null
                            } else {
                                val since: Long = checkNotNull(outage).startedAtNanos
                                outage = null
                                refusal = null
                                reconnector = null
                                adopt(opened)
                                changed.signalAll()
                                Duration.ofNanos(System.nanoTime() - since).toSeconds()
                            }
                        }
                        if (seconds == null) {
                            closeQuietly(opened, firstAttemptLog)
                            return
                        }
                        // The tunnel is up and the callers of endpoint() are released: from here
                        // on a log call that does not return holds up nobody.
                        reportLoss()
                        log.info {
                            "The SSH tunnel through the bastion $bastion is re-established on " +
                                "$endpoint, after $attempt attempts in $seconds seconds."
                        }
                        return
                    } catch (e: SshTunnelAttemptFailure) {
                        e
                    } catch (e: Exception) {
                        if (isClosed) {
                            return
                        }
                        SshTunnelAttemptFailure(
                            SshTunnelFailureKind.NETWORK,
                            e,
                            describeRootCause(e),
                        )
                    }
                if (isClosed) {
                    return
                }
                if (failure.kind == SshTunnelFailureKind.HOST_KEY_REFUSED) {
                    // Waiting does not make a bastion trusted, and nothing is sent to one that
                    // is not: the loop ends, and endpoint() reports why.
                    lock.withLock {
                        refusal = RememberedFailure(failure.failure)
                        changed.signalAll()
                    }
                    reportLoss()
                    log.warn {
                        "The SSH tunnel on $endpoint is down and is not re-established in the " +
                            "background: ${failure.reason}"
                    }
                    return
                }
                // The login worked when the tunnel was opened; a bastion that refuses it now is
                // asked again, at the maximum pause.
                pause =
                    if (failure.kind == SshTunnelFailureKind.LOGIN_REFUSED) policy.maxPause
                    else policy.pauseBefore(attempt + 1)
                lock.withLock { outage?.failed(attempt, failure) }
                reportLoss()
                if (attempt <= ATTEMPTS_LOGGED || attempt % ATTEMPTS_LOGGED_EVERY == 0) {
                    log.warn {
                        "Attempt $attempt to re-establish the SSH tunnel through the bastion " +
                            "$bastion on $endpoint failed: ${failure.reason}. Trying again in " +
                            "${pause.toMillis() / 1000.0} seconds."
                    }
                }
            }
        } finally {
            lock.withLock {
                if (reconnector === Thread.currentThread()) {
                    reconnector = null
                }
                changed.signalAll()
            }
            // For the ways out before the first attempt was over: the manager was closed.
            reportLoss()
        }
    }

    /** What a caller of [endpoint] gets when the tunnel is not back within its wait. */
    private fun stillLost(endpoint: SshTunnelEndpoint): TransientErrorException {
        val bastion: String = checkNotNull(connector).bastionAddress
        val outage: Outage = checkNotNull(outage)
        val last: SshTunnelAttemptFailure? = outage.lastFailure
        if (last?.kind == SshTunnelFailureKind.LOCAL_PORT_IN_USE) {
            return SshTunnelTransientErrorException(
                "The SSH tunnel through the bastion $bastion was lost, and it cannot be " +
                    "re-established on its local port ${endpoint.port}: the port is in use by " +
                    "something else. The database connections of this run point at that port, " +
                    "so the tunnel does not move to another one. The connector keeps trying.",
                last,
            )
        }
        val seconds: Long = Duration.ofNanos(System.nanoTime() - outage.startedAtNanos).toSeconds()
        val progress: String =
            if (last == null) {
                "the first attempt has not ended yet"
            } else {
                "${outage.attempts} attempts failed, the latest because ${last.reason}"
            }
        return SshTunnelTransientErrorException(
            "The SSH tunnel through the bastion $bastion was lost $seconds seconds ago and is " +
                "not re-established yet: $progress. The connector keeps trying.",
            last,
        )
    }

    /** One connection attempt that [close] can end from another thread. Call without the lock. */
    private fun connect(
        connector: SshTunnelConnector,
        localPort: Int,
        logLines: SshHeldLog = SshHeldLog.NONE,
    ): SshTunnelConnection {
        try {
            val opened: SshTunnelConnection =
                connector.connect(localPort, logLines) { client ->
                    connecting = client
                    clientObserver(client)
                    // close() either saw the client above and stops it, or is seen here.
                    checkNotClosed()
                }
            if (isClosed) {
                opened.close(logLines)
            }
            checkNotClosed()
            return opened
        } catch (e: Exception) {
            if (isClosed && e !is SshTunnelClosedException) {
                throw SshTunnelClosedException(closedMessage()).apply { addSuppressed(e) }
            }
            throw e
        } finally {
            connecting = null
        }
    }

    /** Call with the lock held. */
    private fun adopt(opened: SshTunnelConnection) {
        connection = opened
        opened.onClosed { onConnectionLost(opened) }
    }

    /**
     * Runs on a thread of the SSH client when the session of [lost] is closed, and must not block:
     * the lock is only ever held for a moment.
     */
    private fun onConnectionLost(lost: SshTunnelConnection) {
        lock.withLock {
            if (!isClosed && connection === lost) {
                startReconnector()
            }
        }
    }

    private fun closeQuietly(
        dropped: SshTunnelConnection,
        logLines: SshHeldLog = SshHeldLog.NONE,
    ) {
        try {
            dropped.close(logLines)
        } catch (e: Exception) {
            logLines.log {
                log.warn { "The SSH client did not stop cleanly: ${describeRootCause(e)}" }
            }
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
            throw SshTunnelClosedException(closedMessage())
        }
    }

    private fun closedMessage(): String = "The SSH tunnel manager is closed: $this"

    /** The loss that the background reconnect works on. Guarded by the lock of the manager. */
    private class Outage {
        val startedAtNanos: Long = System.nanoTime()
        var attempts: Int = 0
            private set

        var lastFailure: SshTunnelAttemptFailure? = null
            private set

        fun failed(attempt: Int, failure: SshTunnelAttemptFailure) {
            attempts = attempt
            lastFailure = failure
        }
    }

    companion object {
        /** Every manager of the process; closed by its JVM shutdown hook. */
        internal val processRegistry = SshTunnelRegistry(installShutdownHook = true)

        /** How long [close] waits for the background reconnect to end. */
        private val RECONNECTOR_JOIN: Duration = Duration.ofSeconds(5)

        /** The first failed attempts of a reconnect are logged, then one in this many. */
        private const val ATTEMPTS_LOGGED = 5
        private const val ATTEMPTS_LOGGED_EVERY = 20

        /**
         * Returns the manager for the tunnel of [configuration], creating it on first use. The same
         * as the other [of] with the members of the configuration.
         */
        @JvmStatic
        fun of(configuration: SshTunnelConfiguration): SshTunnelManager =
            of(
                configuration.realHost,
                configuration.realPort,
                configuration.sshTunnel,
                configuration.sshConnectionOptions,
            )

        /**
         * Returns the manager for the tunnel to the database at [host] and [port], creating it on
         * first use. Equal arguments return the same manager until it is closed. Nothing is opened
         * by this call.
         *
         * @param host the database host; white space around it is dropped
         * @param sshTunnel the `tunnel_method` of the configuration; [SshNoTunnelMethod] or null
         *   for a direct connection
         * @param connectionOptions the keep-alive settings; a connector that has none to pass gets
         *   [SshConnectionOptions.DEFAULT], which is also what a source configuration without the
         *   additional parameters gets
         * @throws IllegalStateException when the configuration has a tunnel and the process is
         *   exiting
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
                SshTunnelKey(host.trim(), port, sshTunnel ?: SshNoTunnelMethod, connectionOptions),
            )

        /**
         * Closes every open manager of the process, now. Managers can be made and opened again
         * afterwards: this is for tests and for programs that embed a connector. When the process
         * exits, the JVM shutdown hook closes the managers and, unlike this, also stops [of] and
         * [endpoint] from opening new tunnels.
         */
        @JvmStatic
        fun closeAll() {
            processRegistry.closeAll()
        }
    }
}

/**
 * What the connector runner calls right before it ends the process: closes every SSH tunnel, in at
 * most [SshTunnelRegistry.SHUTDOWN_LIMIT], and lets no tunnel be opened from then on. The JVM
 * shutdown hook does the same for a process that ends in another way; it runs next to the hook that
 * stops the logging, so what it logs can be lost.
 */
@PublishedApi
internal fun closeSshTunnelsBeforeExit() {
    try {
        SshTunnelManager.processRegistry.exit()
    } catch (e: Exception) {
        log.warn { "The SSH tunnels were not closed cleanly: ${e.javaClass.name}." }
    }
}

/** What [SshTunnelManager] throws once it is closed, or once the process is exiting. */
internal class SshTunnelClosedException(message: String) : IllegalStateException(message)

/** A failure that is thrown again, for a while, without contacting the bastion. */
internal class RememberedFailure(val failure: Throwable) {
    private val atNanos: Long = System.nanoTime()

    fun isFresh(cooldown: Duration): Boolean = System.nanoTime() - atNanos < cooldown.toNanos()
}

/**
 * A remembered or shared failure is thrown to more than one caller. The connector error types get a
 * new exception with the same message each time, so that each caller sees its own stack trace.
 */
private fun rethrowable(failure: Throwable): Throwable =
    when (failure) {
        is SshTunnelConfigErrorException ->
            SshTunnelConfigErrorException(failure.message.orEmpty(), failure.cause)
        is SshTunnelTransientErrorException ->
            SshTunnelTransientErrorException(failure.message.orEmpty(), failure.cause)
        is ConfigErrorException -> ConfigErrorException(failure.message.orEmpty(), failure.cause)
        is TransientErrorException ->
            TransientErrorException(failure.message.orEmpty(), failure.cause)
        else -> failure
    }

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

    /**
     * A SHA-256 digest of every member, the secret ones included: equal for equal keys, and of no
     * use to read a key or a password back. The registry files what it remembers about a
     * configuration under it, so that it does not have to keep the configuration.
     */
    fun digest(): String {
        val members: List<Any?> =
            listOf(remoteHost, remotePort, options) +
                when (method) {
                    is SshKeyAuthTunnelMethod ->
                        listOf("key", method.host, method.port, method.user, method.key) +
                            listOf(
                                method.sshKeyPassphrase,
                                method.trustedHostKeys,
                                method.trustedHostCaKeys,
                            )
                    is SshPasswordAuthTunnelMethod ->
                        listOf("password", method.host, method.port, method.user) +
                            listOf(
                                method.password,
                                method.trustedHostKeys,
                                method.trustedHostCaKeys,
                            )
                    SshNoTunnelMethod -> listOf("none")
                }
        val sha256: MessageDigest = MessageDigest.getInstance("SHA-256")
        for (member in members) {
            val bytes: ByteArray = member?.toString().orEmpty().toByteArray()
            // Length first, and whether there is a value: members cannot run into each other.
            sha256.update("${if (member == null) "-" else bytes.size}:".toByteArray())
            sha256.update(bytes)
        }
        return HexFormat.of().formatHex(sha256.digest())
    }
}

/**
 * How a lost tunnel is re-established, and how long callers wait.
 *
 * The background reconnect makes its first attempt at once and pauses before every later one: the
 * pause starts at [initialPause] and doubles up to [maxPause], and stays there for as long as the
 * tunnel is down. With the defaults: 1, 2, 4, 8, 16, 16, ... seconds. An attempt itself ends at
 * once when the bastion refuses the connection and after 15 seconds when nothing answers.
 */
internal data class SshTunnelReconnectPolicy(
    val initialPause: Duration = Duration.ofSeconds(1),
    val maxPause: Duration = Duration.ofSeconds(16),
    /**
     * A connection that is lost sooner than this after it was established counts as short-lived.
     * After the second short-lived connection in a row the reconnect pauses before its first
     * attempt as well, as if the connections before it had been failed attempts.
     */
    val stableAfter: Duration = Duration.ofSeconds(30),
    /** How long a caller of `endpoint()` waits for a lost tunnel before it gets an error. */
    val callerWait: Duration = Duration.ofSeconds(60),
    /**
     * For how long a refused host key (first connection or reconnect) or a refused login (first
     * connection) is thrown again without contacting the bastion. Each call after that tries once.
     */
    val failureCooldown: Duration = Duration.ofSeconds(30),
    /**
     * A session whose keep-alive requests got no reply for about this long is closed by the client
     * and re-established. Long on purpose: closing a session ends the database connections in it.
     */
    val silentAfter: Duration = SshTunnelConnector.DEFAULT_SILENT_AFTER,
    /** How long the connection, and then the key exchange with the login, may each take. */
    val attemptTimeout: Duration = SshTunnelConnector.DEFAULT_TIMEOUT,
) {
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
    private val policy: SshTunnelReconnectPolicy = SshTunnelReconnectPolicy.DEFAULT,
    private val clientObserver: (SshClient) -> Unit = {},
) {
    private val managers = ConcurrentHashMap<SshTunnelKey, SshTunnelManager>()

    /** First connections that were refused, by [SshTunnelKey.digest]; see [rememberFailure]. */
    private val refusals = ConcurrentHashMap<String, RememberedFailure>()
    private val shutdownHookInstalled = AtomicBoolean()
    private val exiting = AtomicBoolean()

    /**
     * What runs when the JVM shuts down. A connector process ends with `exitProcess`, which runs
     * the shutdown hooks and waits for them, so the time this takes is bounded by [SHUTDOWN_LIMIT].
     * From here on no manager is handed out and no tunnel is opened: threads of the connector are
     * still running, and one of them asking for an endpoint must not bring a tunnel back.
     */
    val shutdownHook = Thread({ exit() }, "ssh-tunnel-shutdown")

    /** Number of managers that own a tunnel and are not closed. */
    val size: Int
        get() = managers.size

    /** True once the shutdown hook ran. */
    val isExiting: Boolean
        get() = exiting.get()

    fun get(key: SshTunnelKey): SshTunnelManager {
        if (key.method !is SshBastionTunnelMethod) {
            // Nothing to share and nothing to close.
            return SshTunnelManager(key, registry = null)
        }
        while (true) {
            checkNotExiting()
            val manager: SshTunnelManager =
                managers.computeIfAbsent(key) {
                    ensureShutdownHook()
                    SshTunnelManager(it, this, policy, clientObserver)
                }
            if (isExiting) {
                // Made while the shutdown hook was taking stock: it may have been missed.
                manager.close()
                continue
            }
            if (!manager.isClosed) {
                return manager
            }
            // Closed between the lookup and here; close() removes it as well.
            managers.remove(key, manager)
        }
    }

    /**
     * Puts [manager] back after [remove], unless another manager has the key by now.
     *
     * @return the manager that has the key
     */
    fun attach(key: SshTunnelKey, manager: SshTunnelManager): SshTunnelManager {
        checkNotExiting()
        val registered: SshTunnelManager =
            managers.compute(key) { _, present ->
                if (present == null || present.isClosed) manager else present
            }!!
        if (isExiting) {
            registered.close()
            checkNotExiting()
        }
        return registered
    }

    fun remove(key: SshTunnelKey, manager: SshTunnelManager) {
        managers.remove(key, manager)
    }

    /**
     * Remembers that the first connection for [key] was refused, for the cool-down of the policy.
     * The manager of a first connection that failed is not kept, and the next request makes a new
     * one: without this, every request would dial the bastion and present the login again.
     */
    fun rememberFailure(key: SshTunnelKey, failure: Throwable) {
        refusals.values.removeIf { !it.isFresh(policy.failureCooldown) }
        refusals[key.digest()] = RememberedFailure(failure)
    }

    /** The refusal of the first connection for [key], while it is fresh. */
    fun rememberedFailure(key: SshTunnelKey): Throwable? {
        if (refusals.isEmpty()) return null
        val digest: String = key.digest()
        val remembered: RememberedFailure = refusals[digest] ?: return null
        if (remembered.isFresh(policy.failureCooldown)) {
            return remembered.failure
        }
        refusals.remove(digest, remembered)
        return null
    }

    /**
     * Closes every manager, each on a thread of its own, and waits for them for at most
     * [SHUTDOWN_LIMIT] in total. New managers can be made afterwards.
     */
    fun closeAll() {
        closeInParallel(managers.values.toList(), SHUTDOWN_LIMIT)
    }

    /** What the shutdown hook does: [closeAll], and nothing is opened from here on. */
    fun exit() {
        exiting.set(true)
        closeAll()
    }

    private fun checkNotExiting() {
        if (isExiting) {
            throw SshTunnelClosedException(
                "The connector is shutting down: no SSH tunnel is opened any more.",
            )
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

/**
 * Closes [closeables], each on a daemon thread of its own, and returns when all of them are closed
 * or [limit] is over, whichever comes first: one that is slow to close takes nothing away from the
 * others. One that fails to close does not keep the others open either.
 */
internal fun closeInParallel(closeables: Collection<AutoCloseable>, limit: Duration) {
    val closers: List<Thread> = closeables.map { closeable ->
        val closer =
            Thread(
                {
                    try {
                        closeable.close()
                    } catch (e: Exception) {
                        log.warn { "An SSH tunnel was not closed cleanly: ${e.javaClass.name}." }
                    }
                },
                "ssh-tunnel-close",
            )
        closer.isDaemon = true
        closer.start()
        closer
    }
    val deadline: Long = System.nanoTime() + limit.toNanos()
    for (closer in closers) {
        val remaining: Long = deadline - System.nanoTime()
        if (remaining <= 0) {
            break
        }
        closer.join(Duration.ofNanos(remaining))
    }
}
