/*
 * Copyright (c) 2020-2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.commons.logging.logback

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.encoder.EncoderBase
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.module.SimpleModule
import io.airbyte.commons.jackson.MoreMappers
import io.airbyte.commons.logging.CancellationExceptionSerializer
import io.airbyte.commons.logging.LogEvent
import io.airbyte.commons.logging.LogEvents
import io.airbyte.commons.logging.StackTraceElementSerializer
import io.airbyte.commons.logging.toLogEvent
import kotlinx.coroutines.CancellationException

val EMPTY_BYTES: ByteArray = ByteArray(0)
val NEW_LINE = "\n".toByteArray()

/**
 * Custom Logback [EncoderBase] that converts [ILoggingEvent] events into structured Airbyte [io.airbyte.commons.logging.LogEvent] events.
 */
class AirbyteLogEventEncoder : EncoderBase<ILoggingEvent>() {
  private val objectMapper =
    MoreMappers.initMapper().apply {
      // Avoid failing on empty bean properties inside throwables (e.g. io.grpc.Metadata trailers).
      disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
    }

  override fun headerBytes(): ByteArray = EMPTY_BYTES

  override fun footerBytes(): ByteArray = EMPTY_BYTES

  /**
   * Converts the list of [ILoggingEvent] events into a [io.airbyte.commons.logging.LogEvents] document.
   *
   * @param loggingEvents A list of [ILoggingEvent] events.
   * @return A JSON string representation of a [io.airbyte.commons.logging.LogEvents] document containing
   *  a structured log event for each Logback logging event.
   */
  fun bulkEncode(loggingEvents: List<ILoggingEvent>): String {
    val logEvents = loggingEvents.map(::safeToLogEvent)
    return try {
      objectMapper.writeValueAsString(LogEvents(events = logEvents))
    } catch (_: Exception) {
      val sanitizedEvents = logEvents.map(::ensureSerializable)
      objectMapper.writeValueAsString(LogEvents(events = sanitizedEvents))
    }
  }

  override fun encode(loggingEvent: ILoggingEvent): ByteArray {
    val logEvent = safeToLogEvent(loggingEvent)
    return try {
      objectMapper.writeValueAsBytes(logEvent) + NEW_LINE
    } catch (e: Exception) {
      // Never let an IOException (including Jackson's JsonProcessingException) escape encode():
      // Logback's OutputStreamAppender treats it as an I/O failure and permanently stops the appender.
      serializeFallbackEvent(logEvent, e)
    }
  }

  override fun start() {
    super.start()
    val structuredLogEventModule = SimpleModule()
    structuredLogEventModule.addSerializer(StackTraceElement::class.java, StackTraceElementSerializer())
    structuredLogEventModule.addSerializer(CancellationException::class.java, CancellationExceptionSerializer())
    objectMapper.registerModule(structuredLogEventModule)
  }

  private fun safeToLogEvent(loggingEvent: ILoggingEvent): LogEvent =
    try {
      loggingEvent.toLogEvent()
    } catch (e: Exception) {
      LogEvent(
        timestamp = loggingEvent.timeStamp,
        message = "${loggingEvent.formattedMessage.orEmpty()} [Failed to convert log event: ${e.message ?: e::class.java.simpleName}]",
        level = loggingEvent.level?.toString() ?: "INFO",
      )
    }

  private fun ensureSerializable(logEvent: LogEvent): LogEvent =
    try {
      objectMapper.writeValueAsBytes(logEvent)
      logEvent
    } catch (e: Exception) {
      val fallback = toFallbackLogEvent(logEvent, e)
      try {
        objectMapper.writeValueAsBytes(fallback)
        fallback
      } catch (_: Exception) {
        toMinimalLogEvent(logEvent)
      }
    }

  private fun serializeFallbackEvent(
    logEvent: LogEvent,
    serializationError: Exception,
  ): ByteArray =
    try {
      objectMapper.writeValueAsBytes(toFallbackLogEvent(logEvent, serializationError)) + NEW_LINE
    } catch (_: Exception) {
      objectMapper.writeValueAsBytes(toMinimalLogEvent(logEvent)) + NEW_LINE
    }

  private fun toFallbackLogEvent(
    logEvent: LogEvent,
    serializationError: Exception,
  ): LogEvent {
    val stackTrace =
      logEvent.throwable?.let { throwable ->
        runCatching { throwable.stackTraceToString() }
          .getOrElse { "${throwable::class.java.name}: ${throwable.message}" }
      }
    val fallbackMessage =
      buildString {
        append(logEvent.message)
        append(" [Failed to serialize log event: ")
        append(serializationError.message ?: serializationError::class.java.simpleName)
        append("]")
        if (!stackTrace.isNullOrBlank()) {
          append("\n")
          append(stackTrace)
        }
      }
    return logEvent.copy(
      message = fallbackMessage,
      throwable = null,
    )
  }

  private fun toMinimalLogEvent(logEvent: LogEvent): LogEvent =
    LogEvent(
      timestamp = logEvent.timestamp,
      message = logEvent.message,
      level = logEvent.level,
      logSource = logEvent.logSource,
    )
}
