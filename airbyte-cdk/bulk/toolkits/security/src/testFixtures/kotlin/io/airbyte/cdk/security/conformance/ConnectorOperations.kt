/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.command.ConfigurationSpecification
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteTraceMessage
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Runs an operation of the connector on the class path through its command line entry point, in
 * this JVM, and reports it as an [OperationResult]. For the `run` function of a
 * [TlsConformanceHarness] of a connector on the CDK.
 *
 * The output of the result is every message of the connector as one JSON line, then the log events
 * of the JVM during the run (see [ConnectorLogs]), then the stack trace when the entry point threw.
 * The operation succeeded when the entry point returned, no error trace message was written, and a
 * connection status, if there is one, is `SUCCEEDED`.
 */
object ConnectorOperations {
    /**
     * Runs [operation] of a source.
     *
     * @param config the configuration JSON, as [TlsConformanceHarness.config] returned it.
     * @param cloud true to run with the feature flag of Airbyte Cloud.
     */
    fun source(
        operation: String,
        config: String,
        cloud: Boolean,
        catalog: ConfiguredAirbyteCatalog? = null,
        state: List<AirbyteStateMessage>? = null,
    ): OperationResult =
        result(
            CliRunner.source(
                operation,
                JsonConfiguration(Jsons.readTree(config)),
                catalog,
                state,
                *featureFlags(cloud).toTypedArray(),
            ),
        )

    /**
     * Runs [operation] of a destination.
     *
     * @param config the configuration JSON, as [TlsConformanceHarness.config] returned it.
     * @param cloud true to run with the feature flag of Airbyte Cloud.
     * @param messages what the destination reads from its input.
     */
    fun destination(
        operation: String,
        config: String,
        cloud: Boolean,
        catalog: ConfiguredAirbyteCatalog? = null,
        messages: List<AirbyteMessage> = emptyList(),
    ): OperationResult =
        result(
            CliRunner.destination(
                op = operation,
                configContents = config,
                catalog = catalog,
                featureFlags = featureFlags(cloud),
                input = messages.toTypedArray(),
            ),
        )

    /** Runs [runnable], for a harness that builds the call of `CliRunner` itself. */
    fun result(runnable: CliRunnable): OperationResult {
        var thrown: Exception? = null
        val logs: String = ConnectorLogs.capture {
            try {
                runnable.run()
            } catch (e: Exception) {
                thrown = e
            }
        }
        val messages: List<AirbyteMessage> = runnable.results.messages()
        val errors: List<AirbyteErrorTraceMessage> =
            messages
                .filter { it.type == AirbyteMessage.Type.TRACE }
                .mapNotNull { it.trace }
                .filter { it.type == AirbyteTraceMessage.Type.ERROR }
                .mapNotNull { it.error }
        val status: AirbyteConnectionStatus? = runnable.results.statuses().lastOrNull()
        val output = StringBuilder()
        messages.forEach { output.append(Jsons.writeValueAsString(it)).append('\n') }
        output.append(logs)
        thrown?.let { output.append(ConnectorLogs.stackTrace(it)) }
        return OperationResult(
            succeeded =
                thrown == null &&
                    errors.isEmpty() &&
                    (status == null || status.status == AirbyteConnectionStatus.Status.SUCCEEDED),
            configErrorMessage =
                errors
                    .lastOrNull {
                        it.failureType == AirbyteErrorTraceMessage.FailureType.CONFIG_ERROR
                    }
                    ?.message,
            output = output.toString(),
        )
    }

    private fun featureFlags(cloud: Boolean): Set<FeatureFlag> =
        if (cloud) setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT) else emptySet()

    /** A configuration that is written to the configuration file as the JSON it was built from. */
    private class JsonConfiguration(@get:JsonValue val json: JsonNode) :
        ConfigurationSpecification()
}

/** Collects what the JVM logs, for the output of an [OperationResult]. */
object ConnectorLogs {
    /**
     * Runs [block] and returns the log events of all threads during it, one for each line: level,
     * logger, message, and the stack trace of an exception that was logged. It collects what the
     * logging configuration of the process lets through; without Log4j as the logging
     * implementation it collects nothing.
     */
    fun capture(block: () -> Unit): String {
        val collector: LogCollector = LogCollector.start() ?: return "".also { block() }
        try {
            block()
        } finally {
            collector.stop()
        }
        return collector.text()
    }

    /** The stack trace of [throwable], with its causes, as text. */
    fun stackTrace(throwable: Throwable): String {
        val text = StringWriter()
        PrintWriter(text).use { throwable.printStackTrace(it) }
        return text.toString()
    }
}
