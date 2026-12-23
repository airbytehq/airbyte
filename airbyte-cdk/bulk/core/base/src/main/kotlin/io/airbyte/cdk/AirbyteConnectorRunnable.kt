/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings
import io.airbyte.cdk.output.ExceptionClassifier
import io.airbyte.cdk.output.ExceptionHandler
import io.airbyte.cdk.output.OutputConsumer
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Value
import jakarta.inject.Inject
import jakarta.inject.Provider

private val log = KotlinLogging.logger {}

/** [AirbyteConnectorRunner] tells Micronaut to use this [Runnable] as the entry point. */
@SuppressFBWarnings(value = ["NP_NONNULL_RETURN_VIOLATION"], justification = "Micronaut DI")
class AirbyteConnectorRunnable : Runnable {
    @Value("\${airbyte.connector.metadata.docker-repository}") lateinit var connectorName: String

    @Inject lateinit var operationProvider: Provider<Operation>

    @Value("\${airbyte.connector.operation}") lateinit var operationName: String

    @Inject lateinit var outputConsumer: OutputConsumer

    @Inject lateinit var exceptionHandler: ExceptionHandler

    override fun run() {
        try {
            val operation: Operation =
                try {
                    operationProvider.get()!!
                } catch (e: Throwable) {
                    // Logged here in full, dependency injection errors included, because what
                    // gets reported may be only the connector error that they wrap.
                    log.error(e) { "Failed connector operation initialization." }
                    handleInitializationException(e)
                    return
                }
            log.info { "Executing ${operation::class} operation." }
            try {
                operation.execute()
            } catch (e: Throwable) {
                log.error(e) { "Failed ${operation::class} operation execution." }
                handleOperationException(e)
            }
        } finally {
            log.info { "Flushing output consumer prior to shutdown." }
            outputConsumer.close()
            log.info { "Completed integration: $connectorName." }
        }
    }

    /**
     * Handles a failure to create the operation, in other words a failure of Micronaut to create
     * one of the beans that the operation depends on, such as the connector configuration.
     *
     * Micronaut wraps what the bean threw in its own exceptions. When a [ConnectorErrorException]
     * is in there, it is what the connector has to say about the failure, so it gets reported as it
     * is: the same message and the same failure type as when the operation throws it while
     * executing. The outermost one is picked, as [io.airbyte.cdk.output.DefaultExceptionClassifier]
     * does. Any other failure is reported as a generic configuration error, because the message of
     * a dependency injection error is of no use to a user.
     */
    private fun handleInitializationException(e: Throwable) {
        if (operationName == "check") {
            // A check hands the failure to the exception handler as it is, injection errors
            // included, which is what it did before the other operations got the rule above.
            handleOperationException(e)
            return
        }
        val connectorError: Throwable? =
            ExceptionClassifier.unwind(e) { it is ConnectorErrorException }
        handleOperationException(
            connectorError ?: ConfigErrorException("Failed to initialize connector operation", e),
        )
    }

    private fun handleOperationException(e: Throwable) {
        if (operationName == "check") {
            // During check, we don't fail the command on uncaught error. We assume the check as
            // failed and return a trace + a connection status message.
            val (errorTraceMessage, connectionStatusMessage) =
                exceptionHandler.handleCheckFailure(e)
            outputConsumer.accept(errorTraceMessage)
            outputConsumer.accept(connectionStatusMessage)
        } else {
            outputConsumer.accept(exceptionHandler.handle(e))
            throw e
        }
    }
}
