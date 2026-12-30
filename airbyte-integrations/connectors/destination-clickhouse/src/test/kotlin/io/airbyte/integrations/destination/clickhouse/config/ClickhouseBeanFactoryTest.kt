/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.clickhouse.config

import com.clickhouse.client.api.ClientConfigProperties
import com.clickhouse.data.ClickHouseFormat
import com.sun.net.httpserver.HttpServer
import io.airbyte.integrations.destination.clickhouse.spec.ClickhouseConfiguration
import io.mockk.every
import io.mockk.mockk
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

class ClickhouseBeanFactoryTest {
    private val factory = ClickhouseBeanFactory()
    private val config =
        mockk<ClickhouseConfiguration> {
            every { username } returns "default"
            every { password } returns ""
            every { enableJson } returns false
        }

    @Test
    fun `client uses a two second HTTP keep-alive`() {
        factory.clickhouseClient(config, loopbackEndpoint(8123)).use { client ->
            assertEquals(
                "2000",
                client.configuration[ClientConfigProperties.HTTP_KEEP_ALIVE_TIMEOUT.key],
            )
        }
    }

    @Test
    @Timeout(20)
    fun `inserts reuse a connection only before keep-alive expires`() {
        val remotePorts = LinkedBlockingQueue<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                it.requestBody.transferTo(OutputStream.nullOutputStream())
                remotePorts.add(it.remoteAddress.port)
                it.responseHeaders.set("Keep-Alive", "timeout=30")
                it.sendResponseHeaders(200, -1)
            }
        }
        server.start()
        try {
            factory.clickhouseClient(config, loopbackEndpoint(server.address.port)).use { client ->
                fun insertAndGetRemotePort(): Int {
                    client
                        .insert(
                            "test_table",
                            byteArrayOf(1).inputStream(),
                            ClickHouseFormat.RowBinary,
                        )
                        .get()
                        .close()
                    return remotePorts.remove()
                }

                val initialPort = insertAndGetRemotePort()
                assertEquals(initialPort, insertAndGetRemotePort())
                Thread.sleep(2_100)
                assertNotEquals(initialPort, insertAndGetRemotePort())
            }
        } finally {
            server.stop(0)
        }
    }

    private fun loopbackEndpoint(port: Int): String =
        URI("http", null, "127.0.0.1", port, null, null, null).toString()
}
