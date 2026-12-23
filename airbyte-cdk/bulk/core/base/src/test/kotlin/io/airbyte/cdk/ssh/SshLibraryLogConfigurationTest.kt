/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import java.net.URL
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AsyncAppender
import org.apache.logging.log4j.core.appender.ConsoleAppender
import org.apache.logging.log4j.core.config.Configuration
import org.apache.logging.log4j.core.config.ConfigurationSource
import org.apache.logging.log4j.core.config.LoggerConfig
import org.apache.logging.log4j.core.config.xml.XmlConfiguration
import org.apache.logging.log4j.layout.template.json.JsonTemplateLayout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `log4j2.xml`, the log configuration that connectors run with: the loggers of the SSH library
 * write through an appender that does not make them wait, and every other logger writes to the
 * console appender itself, as before. [SshHeldOutputTest] shows what that is for.
 *
 * The configuration is read and built here, not started: nothing is logged with it, and the log
 * configuration of this JVM, `log4j2-test.xml`, stays as it is.
 */
class SshLibraryLogConfigurationTest {
    private val console = "ConsoleJSONAppender"
    private val nonBlocking = "SshLibraryNonBlockingAppender"

    private fun connectorLogConfiguration(): Configuration {
        val found: List<URL> = javaClass.classLoader.getResources("log4j2.xml").toList()
        assertEquals(1, found.size, found.toString())
        // The configuration reads the stream and closes it.
        val source = ConfigurationSource(found.single().openStream(), found.single())
        return XmlConfiguration(LoggerContext("connector-log-configuration"), source).also {
            it.initialize()
        }
    }

    private fun LoggerConfig.appenderNames(): Set<String> = appenders.keys

    @Test
    fun `the loggers of the SSH library write through the appender that does not wait`() {
        val configuration: Configuration = connectorLogConfiguration()
        assertEquals(
            setOf("", "org.apache.sshd", "org.apache.mina"),
            configuration.loggers.keys,
        )
        val root: LoggerConfig = configuration.rootLogger
        for (name in
            listOf(
                "org.apache.sshd",
                "org.apache.sshd.client.session.ClientSessionImpl",
                "org.apache.sshd.common.forward.DefaultForwarder",
                "org.apache.mina",
                "org.apache.mina.core.filterchain.DefaultIoFilterChain",
            )) {
            val logger: LoggerConfig = configuration.getLoggerConfig(name)
            assertEquals(setOf(nonBlocking), logger.appenderNames(), name)
            // Not through the root logger as well: that would write the line twice, and wait.
            assertFalse(logger.isAdditive, name)
            // The level is the root logger's, whatever that is set to.
            assertNull(logger.explicitLevel, name)
            assertSame(root, logger.parent, name)
            assertEquals(root.level, logger.level, name)
        }
    }

    @Test
    fun `every other logger writes to the console appender itself`() {
        val configuration: Configuration = connectorLogConfiguration()
        val root: LoggerConfig = configuration.rootLogger
        assertEquals(setOf(console), root.appenderNames())
        for (name in
            listOf(
                "io.airbyte.cdk.ssh.SshTunnelManager",
                "io.airbyte.cdk.output.StdoutOutputConsumer",
                "io.debezium.connector.postgresql.PostgresConnector",
                "com.zaxxer.hikari.pool.HikariPool",
                // Other packages of the same vendor, and names that only begin alike.
                "org.apache.kafka.clients.NetworkClient",
                "org.apache.sshdx.Client",
                "org.apache.minarets.Tower",
                "org.apache",
            )) {
            assertSame(root, configuration.getLoggerConfig(name), name)
        }
    }

    @Test
    fun `the appender that does not wait drops lines when its buffer is full`() {
        val configuration: Configuration = connectorLogConfiguration()
        val appender: AsyncAppender =
            assertInstanceOf(AsyncAppender::class.java, configuration.getAppender(nonBlocking))
        // A full buffer drops the line; it does not wait for room.
        assertFalse(appender.isBlocking)
        assertEquals(4096, appender.queueCapacity)
        // No appender for the lines that are dropped: the thread that logs would write to it.
        assertNull(appender.errorRef)
        // The lines go to the console appender of every other line, with its layout, and carry
        // the class, method and line of the caller, which that layout prints.
        assertEquals(listOf(console), appender.appenderRefStrings.toList())
        assertTrue(appender.isIncludeLocation)
        val consoleAppender: ConsoleAppender =
            assertInstanceOf(ConsoleAppender::class.java, configuration.getAppender(console))
        assertInstanceOf(JsonTemplateLayout::class.java, consoleAppender.layout)
        assertEquals(setOf(console, nonBlocking), configuration.appenders.keys)
    }
}
