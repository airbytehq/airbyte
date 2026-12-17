/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.util.concurrent.ConcurrentLinkedQueue
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property

/**
 * A Log4j appender on the root logger that keeps the events of all threads as text until it is
 * stopped. It is added to the running configuration and removed again; it changes no other
 * appender.
 */
internal class LogCollector private constructor(private val context: LoggerContext) {
    private val lines = ConcurrentLinkedQueue<String>()

    private val appender =
        object :
            AbstractAppender(
                "tls-conformance-${System.identityHashCode(this)}",
                null,
                null,
                true,
                Property.EMPTY_ARRAY,
            ) {
            override fun append(event: LogEvent) {
                val line = StringBuilder()
                line.append(event.level).append(' ').append(event.loggerName).append(' ')
                line.append(event.message.formattedMessage).append('\n')
                event.thrown?.let { line.append(ConnectorLogs.stackTrace(it)) }
                lines += line.toString()
            }
        }

    fun stop() {
        context.configuration.rootLogger.removeAppender(appender.name)
        context.updateLoggers()
        appender.stop()
    }

    fun text(): String = lines.joinToString("")

    companion object {
        /** Null when the logging implementation of the process is not Log4j. */
        fun start(): LogCollector? {
            val context: LoggerContext =
                LogManager.getContext(false) as? LoggerContext ?: return null
            val collector = LogCollector(context)
            collector.appender.start()
            context.configuration.rootLogger.addAppender(collector.appender, Level.ALL, null)
            context.updateLoggers()
            return collector
        }
    }
}
