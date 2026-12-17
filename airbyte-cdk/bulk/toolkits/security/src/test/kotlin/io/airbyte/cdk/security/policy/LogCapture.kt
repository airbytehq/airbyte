/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.policy

import java.util.concurrent.CopyOnWriteArrayList
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property

/** A log event as a test reads it. */
internal data class CapturedLog(val level: String, val logger: String, val message: String)

/**
 * Collects the log events of the thread that created it, as far as the logging configuration of the
 * process lets them through, while it is open. It removes itself on [close].
 *
 * Events of other threads are left out, so that test classes that run at the same time do not see
 * each other's log lines.
 */
internal class LogCapture : AutoCloseable {
    private val captured = CopyOnWriteArrayList<CapturedLog>()
    private val context: LoggerContext = LogManager.getContext(false) as LoggerContext
    private val thread: Thread = Thread.currentThread()

    private val appender =
        object :
            AbstractAppender(
                "capture-${System.identityHashCode(this)}",
                null,
                null,
                true,
                Property.EMPTY_ARRAY,
            ) {
            override fun append(event: LogEvent) {
                if (Thread.currentThread() !== thread) {
                    return
                }
                captured +=
                    CapturedLog(
                        level = event.level.name(),
                        logger = event.loggerName,
                        message = event.message.formattedMessage,
                    )
            }
        }

    init {
        appender.start()
        context.configuration.rootLogger.addAppender(appender, Level.ALL, null)
        context.updateLoggers()
    }

    /** The events so far, in order. */
    val events: List<CapturedLog>
        get() = captured.toList()

    override fun close() {
        context.configuration.rootLogger.removeAppender(appender.name)
        context.updateLoggers()
        appender.stop()
    }
}
