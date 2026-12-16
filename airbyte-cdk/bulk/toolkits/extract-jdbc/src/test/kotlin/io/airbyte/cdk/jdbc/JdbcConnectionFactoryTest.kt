/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.jdbc

import io.airbyte.cdk.h2.H2TestFixture
import io.airbyte.cdk.h2source.H2SourceConfigurationFactory
import io.airbyte.cdk.h2source.H2SourceConfigurationSpecification
import io.airbyte.cdk.ssh.SshBastionContainer
import io.airbyte.cdk.ssh.SshTunnelEndpoint
import io.airbyte.cdk.ssh.SshTunnelManager
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.airbyte.cdk.ssh.TunnelSession
import io.airbyte.cdk.testcontainers.DOCKER_HOST_FROM_WITHIN_CONTAINER
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.testcontainers.Testcontainers

class JdbcConnectionFactoryTest {
    val h2 = H2TestFixture()

    init {
        Testcontainers.exposeHostPorts(h2.port)
    }

    val sshBastion = SshBastionContainer(tunnelingToHostPort = h2.port)

    /** The factories of a test; their tunnels are closed when it ends. */
    private val factories = mutableListOf<JdbcConnectionFactory>()

    private fun factory(configPojo: H2SourceConfigurationSpecification): JdbcConnectionFactory =
        JdbcConnectionFactory(H2SourceConfigurationFactory().make(configPojo)).also {
            factories.add(it)
        }

    private fun tunnelled(method: SshTunnelMethodConfiguration) =
        H2SourceConfigurationSpecification().apply {
            host = DOCKER_HOST_FROM_WITHIN_CONTAINER // required only because of container
            port = h2.port
            database = h2.database
            setTunnelMethodValue(method)
        }

    /**
     * A tunnel that is left open is re-established for as long as the JVM runs, once its bastion is
     * gone; the manager closes it, a factory does not own it.
     */
    @AfterEach
    fun closeTunnels() {
        factories.forEach { it.tunnelManager.close() }
        sshBastion.close()
    }

    @Test
    fun testVanilla() {
        val configPojo =
            H2SourceConfigurationSpecification().apply {
                port = h2.port
                database = h2.database
            }
        val factory = factory(configPojo)
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
        // Without a tunnel the endpoint is the database, and there is nothing to own.
        Assertions.assertFalse(factory.tunnelManager.isTunnelled)
        Assertions.assertEquals(h2.port, factory.tunnelEndpoint().port)
        Assertions.assertEquals(h2.port, factory.ensureTunnelSession().address.port)
        Assertions.assertSame(factory.ensureTunnelSession(), factory.ensureTunnelSession())
    }

    @Test
    fun testSshKeyAuth() {
        val factory = factory(tunnelled(sshBastion.outerKeyAuthTunnelMethod))
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
    }

    @Test
    fun testSshPasswordAuth() {
        val factory = factory(tunnelled(sshBastion.outerPasswordAuthTunnelMethod))
        Assertions.assertEquals("H2", factory.get().metaData.databaseProductName)
    }

    @Test
    fun testFactoriesOfOneConfigurationShareOneTunnel() {
        // Two factories, each made for its own, equal, configuration.
        val first = factory(tunnelled(sshBastion.outerPasswordAuthTunnelMethod))
        val second = factory(tunnelled(sshBastion.outerPasswordAuthTunnelMethod))
        Assertions.assertTrue(first.tunnelManager.isTunnelled)
        Assertions.assertSame(first.tunnelManager, second.tunnelManager)
        first.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }

        // One tunnel, one endpoint, in the new form and in the old one.
        val endpoint: SshTunnelEndpoint = first.tunnelEndpoint()
        Assertions.assertEquals(endpoint, second.tunnelEndpoint())
        val session: TunnelSession = second.ensureTunnelSession()
        Assertions.assertEquals(endpoint.host, session.address.hostName)
        Assertions.assertEquals(endpoint.port, session.address.port)
        Assertions.assertSame(session, second.ensureTunnelSession())
        Assertions.assertEquals(session.address, first.ensureTunnelSession().address)
        second.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }

        // Closing a session closes nothing; the tunnel belongs to the manager.
        session.close()
        second.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }

        // Closing the manager closes the tunnel. The factories then share a new one, and do not
        // hand out the address of the old one.
        val closed: SshTunnelManager = first.tunnelManager
        closed.close()
        Assertions.assertTrue(closed.isClosed)
        Assertions.assertNotSame(closed, first.tunnelManager)
        Assertions.assertSame(first.tunnelManager, second.tunnelManager)
        second.get().use { Assertions.assertEquals("H2", it.metaData.databaseProductName) }
        val reopened: SshTunnelEndpoint = second.tunnelEndpoint()
        Assertions.assertEquals(reopened.port, second.ensureTunnelSession().address.port)
        Assertions.assertEquals(reopened.port, first.ensureTunnelSession().address.port)
    }
}
