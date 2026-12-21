/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.apache.sshd.common.FactoryManager
import org.apache.sshd.common.io.IoAcceptor
import org.apache.sshd.common.io.IoHandler
import org.apache.sshd.common.io.IoServiceFactory
import org.apache.sshd.common.io.IoSession
import org.apache.sshd.common.util.threads.CloseableExecutorService
import org.apache.sshd.mina.MinaServiceFactory
import org.apache.sshd.mina.MinaServiceFactoryFactory
import org.apache.sshd.mina.MinaSession

/**
 * Apache MINA I/O for the SSH client, with a write timeout of [writeTimeout] on the local sockets
 * that port forwarding accepts.
 *
 * MINA closes a socket once a pending write has made no progress for the session's write timeout,
 * which is 60 seconds unless set. With local port forwarding, the tunnel writes the database's
 * responses to a loopback socket that the connector's JDBC driver reads. While the connector is not
 * reading, for instance while it is blocked on output to a busy destination, those writes stall,
 * the SSH channel window fills up and the server stops sending. After 60 seconds of this, MINA
 * closes the forwarded socket and the driver reports an EOF, although the database and the SSH
 * connection are fine.
 *
 * Only accepted sockets are affected. The connection to the SSH server comes from
 * [MinaServiceFactory.createConnector] and keeps MINA's defaults.
 */
internal class LocalForwardMinaServiceFactoryFactory(
    private val writeTimeout: Duration,
) : MinaServiceFactoryFactory() {
    override fun create(manager: FactoryManager): IoServiceFactory =
        LocalForwardMinaServiceFactory(manager, newExecutor(), writeTimeout)
}

internal class LocalForwardMinaServiceFactory(
    manager: FactoryManager,
    executor: CloseableExecutorService?,
    writeTimeout: Duration,
) : MinaServiceFactory(manager, executor) {
    private val writeTimeoutSeconds: Int = minaWriteTimeoutSeconds(writeTimeout)

    override fun createAcceptor(handler: IoHandler): IoAcceptor =
        super.createAcceptor(WriteTimeoutIoHandler(handler, writeTimeoutSeconds))
}

/** Sets the MINA write timeout of each accepted session before [delegate] sees the session. */
private class WriteTimeoutIoHandler(
    private val delegate: IoHandler,
    private val writeTimeoutSeconds: Int,
) : IoHandler by delegate {
    override fun sessionCreated(session: IoSession) {
        (session as? MinaSession)?.session?.config?.writeTimeout = writeTimeoutSeconds
        delegate.sessionCreated(session)
    }
}

/**
 * Converts [timeout] to MINA's write timeout, in whole seconds, where 0 means no timeout. Rounds
 * up, so that a short positive timeout does not become no timeout.
 */
internal fun minaWriteTimeoutSeconds(timeout: Duration): Int {
    if (!timeout.isPositive() || timeout.isInfinite()) {
        return 0
    }
    val wholeSeconds: Long = timeout.inWholeSeconds
    val seconds: Long = if (timeout > wholeSeconds.seconds) wholeSeconds + 1 else wholeSeconds
    return seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
