/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import org.apache.sshd.client.SshClient
import org.apache.sshd.common.io.IoHandler
import org.apache.sshd.common.io.IoServiceFactoryFactory
import org.apache.sshd.common.io.IoSession
import org.apache.sshd.common.util.Readable
import org.apache.sshd.mina.MinaServiceFactoryFactory
import org.apache.sshd.mina.MinaSession
import org.junit.jupiter.api.Test

class TunnelSessionTest {
    @Test
    fun testForwardedSocketsHaveNoWriteTimeout() {
        // MINA's default, which closes a forwarded socket the connector stops reading for 60s.
        assertEquals(60, acceptedSocketWriteTimeout(MinaServiceFactoryFactory()))
        assertEquals(0, acceptedSocketWriteTimeout(NoWriteTimeoutMinaServiceFactoryFactory()))
    }

    /** Accepts one connection, as port forwarding does, and returns its MINA write timeout. */
    private fun acceptedSocketWriteTimeout(factoryFactory: IoServiceFactoryFactory): Int {
        val accepted = CompletableFuture<IoSession>()
        val handler =
            object : IoHandler {
                override fun sessionCreated(session: IoSession) {
                    accepted.complete(session)
                }

                override fun sessionClosed(session: IoSession) {}

                override fun exceptionCaught(session: IoSession, cause: Throwable) {}

                override fun messageReceived(session: IoSession, message: Readable) {}
            }
        SshClient.setUpDefaultClient().use { client ->
            factoryFactory.create(client).use { factory ->
                factory.createAcceptor(handler).use { acceptor ->
                    acceptor.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                    Socket().use { socket ->
                        socket.connect(acceptor.boundAddresses.first())
                        val session = accepted.get(10, TimeUnit.SECONDS) as MinaSession
                        return session.session.config.writeTimeout
                    }
                }
            }
        }
    }
}
