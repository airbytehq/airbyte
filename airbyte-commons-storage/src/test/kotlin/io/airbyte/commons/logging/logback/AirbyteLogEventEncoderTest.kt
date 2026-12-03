/*
 * Copyright (c) 2020-2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.commons.logging.logback

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxy
import ch.qos.logback.core.OutputStreamAppender
import com.fasterxml.jackson.databind.module.SimpleModule
import io.airbyte.commons.jackson.MoreMappers
import io.airbyte.commons.logging.LogEvent
import io.airbyte.commons.logging.LogEvents
import io.airbyte.commons.logging.LogSource
import io.airbyte.commons.logging.StackTraceElementDeserializer
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import ch.qos.logback.core.status.Status as LogbackStatus

internal class AirbyteLogEventEncoderTest {
  private lateinit var encoder: AirbyteLogEventEncoder

  @BeforeEach
  fun setUp() {
    encoder = AirbyteLogEventEncoder()
    encoder.start()
  }

  @Test
  fun testHeaderBytes() {
    assertEquals(EMPTY_BYTES, encoder.headerBytes())
  }

  @Test
  fun testFooterBytes() {
    assertEquals(EMPTY_BYTES, encoder.footerBytes())
  }

  @Test
  fun testConvertingLoggingEventToStructuredEvent() {
    val objectMapper = MoreMappers.initMapper()
    val className = "io.airbyte.TestClass"
    val context = emptyMap<String, String>()
    val methodName = "testMethod"
    val fileName = "TestClass.kt"
    val lineNumber = 12345
    val logLevel = Level.INFO
    val logMessage = "test message"
    val logThreadName = "Test Thread"
    val exception = RuntimeException("test", CancellationException(message = "canceled", cause = NullPointerException("root")))
    val timestamp = 0L
    val event =
      mockEvent(
        className = className,
        methodName = methodName,
        fileName = fileName,
        lineNumber = lineNumber,
        logLevel = logLevel,
        logMessage = logMessage,
        context = context,
        logThreadName = logThreadName,
        exception = exception,
        timestamp = timestamp,
      )

    val structuredBytes = encoder.encode(loggingEvent = event)
    assertEquals(NEW_LINE.last(), structuredBytes.last())
    val structuredEvent = objectMapper.readValue(structuredBytes, LogEvent::class.java)
    assertEquals(LogSource.PLATFORM, structuredEvent.logSource)
    assertEquals(logLevel.toString(), structuredEvent.level)
    assertEquals(logMessage, structuredEvent.message)
    assertEquals(methodName, structuredEvent.caller?.methodName)
    assertEquals(className, structuredEvent.caller?.className)
    assertEquals(lineNumber, structuredEvent.caller?.lineNumber)
    assertEquals(logThreadName, structuredEvent.caller?.threadName)
    assertEquals(exception.message, structuredEvent.throwable?.message)
    assertEquals(timestamp, structuredEvent.timestamp)
  }

  @Test
  fun testEncodingStatusRuntimeExceptionWithNonNullTrailers() {
    val objectMapper =
      MoreMappers.initMapper().apply {
        registerModule(SimpleModule().addDeserializer(StackTraceElement::class.java, StackTraceElementDeserializer()))
      }
    val trailers =
      Metadata().apply {
        put(Metadata.Key.of("x-test-header", Metadata.ASCII_STRING_MARSHALLER), "value")
      }
    val exception = StatusRuntimeException(Status.UNAVAILABLE.withDescription("io exception"), trailers)
    val event = mockEvent(logLevel = Level.ERROR, logMessage = "Error invoking scheduled task", exception = exception)

    val structuredBytes = encoder.encode(loggingEvent = event)
    assertEquals(NEW_LINE.last(), structuredBytes.last())

    val structuredEvent = objectMapper.readValue(structuredBytes, LogEvent::class.java)
    assertEquals(Level.ERROR.toString(), structuredEvent.level)
    assertEquals("Error invoking scheduled task", structuredEvent.message)
    assertEquals(exception.message, structuredEvent.throwable?.message)
  }

  @Test
  fun testEncodingUnserializableThrowableWritesFallbackEventWithStackTrace() {
    val objectMapper = MoreMappers.initMapper()
    val exception = UnserializableThrowable("boom")
    val event = mockEvent(logLevel = Level.ERROR, logMessage = "failing log message", exception = exception)

    val structuredBytes = encoder.encode(loggingEvent = event)
    assertEquals(NEW_LINE.last(), structuredBytes.last())

    val structuredEvent = objectMapper.readValue(structuredBytes, LogEvent::class.java)
    assertEquals(Level.ERROR.toString(), structuredEvent.level)
    assertNull(structuredEvent.throwable)
    assertTrue(structuredEvent.message.contains("failing log message"))
    assertTrue(structuredEvent.message.contains("UnserializableThrowable: boom"))
    assertTrue(structuredEvent.message.contains(AirbyteLogEventEncoderTest::class.java.simpleName))
  }

  @Test
  fun testOutputStreamAppenderRemainsStartedAfterGrpcAndUnserializableExceptions() {
    val loggerContext = LoggerContext()
    val outputStream = ByteArrayOutputStream()
    val appenderEncoder =
      AirbyteLogEventEncoder().apply {
        context = loggerContext
        start()
      }
    val appender =
      OutputStreamAppender<ILoggingEvent>().apply {
        context = loggerContext
        name = PLATFORM_LOGGER_NAME
        this.encoder = appenderEncoder
        this.outputStream = outputStream
        start()
      }

    val grpcException = StatusRuntimeException(Status.UNAVAILABLE.withDescription("io exception"), Metadata())
    val unserializableException = UnserializableThrowable("cannot serialize getter")

    appender.doAppend(mockEvent(logLevel = Level.ERROR, logMessage = "temporal unavailable", exception = grpcException, timestamp = 1L))
    appender.doAppend(mockEvent(logLevel = Level.ERROR, logMessage = "broken bean", exception = unserializableException, timestamp = 2L))
    appender.doAppend(mockEvent(logLevel = Level.INFO, logMessage = "subsequent event still logged", exception = null, timestamp = 3L))

    assertTrue(appender.isStarted)
    val errorStatuses = loggerContext.statusManager.copyOfStatusList.filter { it.level == LogbackStatus.ERROR }
    assertTrue(errorStatuses.isEmpty(), "Unexpected error statuses: $errorStatuses")

    val lines = outputStream.toString(Charsets.UTF_8).trim().lines()
    assertEquals(3, lines.size)

    val objectMapper = MoreMappers.initMapper()
    val events = lines.map { objectMapper.readValue(it, LogEvent::class.java) }
    assertEquals("temporal unavailable", events[0].message)
    assertTrue(events[1].message.contains("broken bean"))
    assertTrue(events[1].message.contains("UnserializableThrowable: cannot serialize getter"))
    assertNull(events[1].throwable)
    assertEquals("subsequent event still logged", events[2].message)

    appender.stop()
    loggerContext.stop()
  }

  @Test
  fun testBulkEncodeHandlesUnserializableAndGrpcExceptions() {
    val objectMapper =
      MoreMappers.initMapper().apply {
        registerModule(SimpleModule().addDeserializer(StackTraceElement::class.java, StackTraceElementDeserializer()))
      }
    val grpcException = StatusRuntimeException(Status.UNAVAILABLE.withDescription("io exception"), Metadata())
    val unserializableException = UnserializableThrowable("bulk boom")

    val json =
      encoder.bulkEncode(
        listOf(
          mockEvent(logLevel = Level.ERROR, logMessage = "grpc error", exception = grpcException, timestamp = 1L),
          mockEvent(logLevel = Level.ERROR, logMessage = "unserializable error", exception = unserializableException, timestamp = 2L),
          mockEvent(logLevel = Level.INFO, logMessage = "normal info", exception = null, timestamp = 3L),
        ),
      )

    val logEvents = objectMapper.readValue(json, LogEvents::class.java)
    assertEquals(3, logEvents.events.size)
    assertEquals("grpc error", logEvents.events[0].message)
    assertEquals(grpcException.message, logEvents.events[0].throwable?.message)
    assertTrue(logEvents.events[1].message.contains("unserializable error"))
    assertTrue(logEvents.events[1].message.contains("UnserializableThrowable: bulk boom"))
    assertNull(logEvents.events[1].throwable)
    assertEquals("normal info", logEvents.events[2].message)
  }

  private fun mockEvent(
    className: String = "io.airbyte.TestClass",
    context: Map<String, String> = emptyMap(),
    methodName: String = "testMethod",
    fileName: String = "TestClass.kt",
    lineNumber: Int = 12345,
    logLevel: Level = Level.INFO,
    logMessage: String = "test message",
    logThreadName: String = "Test Thread",
    exception: Throwable? = null,
    timestamp: Long = 0L,
  ): ILoggingEvent =
    mockk {
      every { callerData } returns arrayOf(StackTraceElement(className, methodName, fileName, lineNumber))
      every { formattedMessage } returns logMessage
      every { level } returns logLevel
      every { loggerName } returns PLATFORM_LOGGER_NAME
      every { mdcPropertyMap } returns context
      every { threadName } returns logThreadName
      every { throwableProxy } returns exception?.let { ThrowableProxy(it) }
      every { timeStamp } returns timestamp
    }

  private class UnserializableThrowable(
    message: String,
  ) : RuntimeException(message) {
    @Suppress("unused")
    val brokenProperty: String
      get() = throw IllegalStateException("property access failed")
  }
}
