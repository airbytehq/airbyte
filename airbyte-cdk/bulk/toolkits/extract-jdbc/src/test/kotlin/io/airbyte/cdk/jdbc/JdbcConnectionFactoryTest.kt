/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.jdbc

import io.airbyte.cdk.h2.H2TestFixture
import io.airbyte.cdk.h2source.H2SourceConfigurationFactory
import io.airbyte.cdk.h2source.H2SourceConfigurationSpecification
import io.airbyte.cdk.ssh.SshBastionContainer
import io.airbyte.cdk.ssh.SshTunnelEndpoint
import io.airbyte.cdk.ssh.SshTunnelManager
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.cdk.testcontainers.DOCKER_HOST_FROM_WITHIN_CONTAINER
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.testcontainers.Testcontainers

class JdbcConnectionFactoryTest {
    val h2 = H2TestFixture()

    init {
        Testcontainers.exposeHostPorts(h2.port)
    }

    val sshBastion = SshBastionContainer(tunnelingToHostPort = h2.port)

    @Test
    fun testVanilla() {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val factory = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo))
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
    }

    @Test
    fun testSshKeyAuth() {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                host = DOCKER_HOST_FROM_WITHIN_CONTAINER // required only because of container
                port = h2.port
                database = h2.database
                setTunnelMethodValue(sshBastion.outerKeyAuthTunnelMethod)
            }
        val factory = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo))
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
    }

    @Test
    fun testSshPasswordAuth() {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                host = DOCKER_HOST_FROM_WITHIN_CONTAINER // required only because of container
                port = h2.port
                database = h2.database
                setTunnelMethodValue(sshBastion.outerPasswordAuthTunnelMethod)
            }
        val factory = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo))
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
    }

    @Test
    fun testFactoriesOfOneConfigurationShareOneTunnel() {
        fun configPojo() =
            H2SourceConfigurationSpecification().apply {
                host = DOCKER_HOST_FROM_WITHIN_CONTAINER // required only because of container
                port = h2.port
                database = h2.database
                setTunnelMethodValue(sshBastion.outerPasswordAuthTunnelMethod)
            }
        // Two factories, each made for its own, equal, configuration.
        val first = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo()))
        val second = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo()))
        Assertions.assertTrue(first.tunnelManager.isTunnelled)
        Assertions.assertSame(first.tunnelManager, second.tunnelManager)
        first.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }

        val endpoint: SshTunnelEndpoint = first.tunnelManager.endpoint()
        val session: TunnelSession = second.ensureTunnelSession()
        Assertions.assertEquals(endpoint.host, session.address.hostName)
        Assertions.assertEquals(endpoint.port, session.address.port)
        Assertions.assertSame(session, first.ensureTunnelSession())
        second.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }

        // Closing the manager closes the tunnel; the factories then share a new one.
        val closed: SshTunnelManager = first.tunnelManager
        closed.close()
        Assertions.assertTrue(closed.isClosed)
        Assertions.assertNotSame(closed, first.tunnelManager)
        Assertions.assertSame(first.tunnelManager, second.tunnelManager)
        second.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }
        second.tunnelManager.close()
    }

    @Test
    fun testVanillaHasNoTunnel() {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val factory = JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo))
        Assertions.assertFalse(factory.tunnelManager.isTunnelled)
        Assertions.assertEquals(h2.port, factory.tunnelManager.endpoint().port)
        Assertions.assertEquals(h2.port, factory.ensureTunnelSession().address.port)
        Assertions.assertSame(factory.ensureTunnelSession(), factory.ensureTunnelSession())
    }
}
