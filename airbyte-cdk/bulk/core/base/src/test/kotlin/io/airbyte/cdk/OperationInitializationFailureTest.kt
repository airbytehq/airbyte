/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk

import io.airbyte.cdk.command.CliRunnerOutputStream
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.ExceptionHandler
import io.airbyte.cdk.output.REGEX_CLASSIFIER_PREFIX
import io.airbyte.cdk.spec.ConfigurationSupplierSpecificationFactory
import io.airbyte.cdk.spec.SpecificationFactory
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.airbyte.protocol.models.v0.AirbyteTraceMessage
import io.airbyte.protocol.models.v0.ConnectorSpecification
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.BeanInstantiationException
import jakarta.inject.Singleton
import java.net.SocketTimeoutException
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

private const val TEST_ENV = "operation-initialization-failure-test"

/**
 * Runs every operation of a source and of a destination through the connector entry point, with a
 * bean two injection levels below the operation failing while Micronaut creates it, and checks the
 * error trace that the platform gets.
 */
class OperationInitializationFailureTest {

    /** What the failing bean throws, and what the runner is expected to report for it. */
    data class Case(
        val name: String,
        val thrown: () -> Throwable,
        /** Failure type and message of the error trace, on every operation but check. */
        val failureType: FailureType,
        val message: String,
        /** The exception which the error trace describes, on every operation but check. */
        val reported: Class<out Throwable>,
        /** Message of the error trace on check; null means the injection error's own message. */
        val checkMessage: String? = message,
    ) {
        override fun toString(): String = name
    }

    @ParameterizedTest(name = "{0} --{1}: {2}")
    @MethodSource("anyOperationButCheck")
    fun testOperationInitializationFailure(
        connectorType: String,
        operation: String,
        case: Case,
    ) {
        val output: BufferingOutputConsumer =
            run(connectorType, operation, case.thrown, exitCode = 1)

        val error: AirbyteErrorTraceMessage = output.singleError()
        Assertions.assertEquals(case.message, error.message)
        Assertions.assertEquals(case.failureType, error.failureType)
        // The trace describes the connector's own exception: its type, message and stack.
        Assertions.assertEquals(case.reported.name, error.internalMessage.substringBefore(':'))
        Assertions.assertEquals(case.reported.name, error.stackTrace.substringBefore(':'))
        Assertions.assertEquals(emptyList<AirbyteConnectionStatus>(), output.statuses())
    }

    @ParameterizedTest(name = "{0} --check: {1}")
    @MethodSource("check")
    fun testCheckInitializationFailure(
        connectorType: String,
        case: Case,
    ) {
        // A failed check is reported in a connection status, the connector exits cleanly.
        val output: BufferingOutputConsumer = run(connectorType, "check", case.thrown, exitCode = 0)

        val error: AirbyteErrorTraceMessage = output.singleError()
        if (case.checkMessage == null) {
            // No connector error to report: check reports the injection error as it is.
            Assertions.assertTrue(
                error.message.startsWith("Error instantiating bean of type"),
                error.message,
            )
        } else {
            Assertions.assertEquals(case.checkMessage, error.message)
        }
        // Check reports every failure as a configuration error.
        Assertions.assertEquals(FailureType.CONFIG_ERROR, error.failureType)
        // Check hands the whole failure to the exception handler, injection error included.
        Assertions.assertEquals(
            BeanInstantiationException::class.java.name,
            error.internalMessage.substringBefore(':'),
        )
        val status: AirbyteConnectionStatus = output.statuses().single()
        Assertions.assertEquals(AirbyteConnectionStatus.Status.FAILED, status.status)
        Assertions.assertEquals(
            String.format(ExceptionHandler.COMMON_EXCEPTION_MESSAGE_TEMPLATE, error.message),
            status.message,
        )
    }

    /**
     * A connector may order its rules ahead of the default exception classifier. The rules then
     * apply to the connector error and to its causes, and no longer to the injection errors.
     */
    @Test
    fun testRuleAheadOfDefaultClassifier() {
        val thrown = {
            ConfigErrorException(
                "Could not open the SSH tunnel.",
                SocketTimeoutException("Connect timed out"),
            )
        }
        val rule = "$REGEX_CLASSIFIER_PREFIX.rules[0]"
        val ruleOnCause: Map<String, String> =
            mapOf(
                "$REGEX_CLASSIFIER_PREFIX.order" to "0",
                "$rule.pattern" to "connect timed out",
                "$rule.input-example" to "java.net.SocketTimeoutException: Connect timed out",
                "$rule.error" to "transient",
                "$rule.output" to "Timed out, will retry.",
            )
        val onCause: AirbyteErrorTraceMessage =
            run("destination", "write", thrown, exitCode = 1, ruleOnCause).singleError()
        Assertions.assertEquals("Timed out, will retry.", onCause.message)
        Assertions.assertEquals(FailureType.TRANSIENT_ERROR, onCause.failureType)

        // A rule with no output of its own reports the message of the exception it matches. The
        // message of an injection error includes the message of its cause, so it used to match
        // first and the rule reported the injection error.
        val ruleOnConnectorError: Map<String, String> =
            mapOf(
                "$REGEX_CLASSIFIER_PREFIX.order" to "0",
                "$rule.pattern" to "SSH tunnel",
                "$rule.input-example" to "Could not open the SSH tunnel.",
                "$rule.error" to "transient",
            )
        val onConnectorError: AirbyteErrorTraceMessage =
            run("destination", "write", thrown, exitCode = 1, ruleOnConnectorError).singleError()
        Assertions.assertEquals("Could not open the SSH tunnel.", onConnectorError.message)
        Assertions.assertEquals(FailureType.TRANSIENT_ERROR, onConnectorError.failureType)
    }

    private fun run(
        connectorType: String,
        operation: String,
        thrown: () -> Throwable,
        exitCode: Int,
        destinationProperties: Map<String, String> = emptyMap(),
    ): BufferingOutputConsumer {
        val out = CliRunnerOutputStream()
        val failure: RuntimeBeanDefinition<InitializationFailure> =
            RuntimeBeanDefinition.builder(InitializationFailure::class.java) {
                    InitializationFailure(thrown())
                }
                .singleton(true)
                .build()
        val args: Array<String> = arrayOf("--$operation")
        val runner: AirbyteConnectorRunner =
            when (connectorType) {
                "source" ->
                    AirbyteSourceRunner(
                        args,
                        additionalMicronautEnvs = listOf(TEST_ENV),
                        systemEnv = emptyMap(),
                        out.beanDefinition,
                        failure,
                    )
                else ->
                    AirbyteDestinationRunner(
                        args,
                        additionalMicronautEnvs = listOf(TEST_ENV),
                        systemEnv = emptyMap(),
                        micronautProperties = destinationProperties,
                        out.beanDefinition,
                        failure,
                    )
            }
        if (exitCode == 0) {
            runner.run<AirbyteConnectorRunnable>()
        } else {
            val exit: ConnectorUncleanExitException = assertThrows {
                runner.run<AirbyteConnectorRunnable>()
            }
            Assertions.assertEquals(exitCode, exit.exitCode)
        }
        return out.results
    }

    private fun BufferingOutputConsumer.singleError(): AirbyteErrorTraceMessage {
        val trace: AirbyteTraceMessage = traces().single()
        Assertions.assertEquals(AirbyteTraceMessage.Type.ERROR, trace.type)
        return trace.error
    }

    companion object {
        const val GENERIC_MESSAGE = "Failed to initialize connector operation"

        /** Wraps [e] as Micronaut does when a bean which is created on demand fails. */
        private fun injectionErrors(e: Throwable): Throwable =
            BeanInstantiationException(
                "Error instantiating bean of type [Outer]",
                BeanInstantiationException("Error instantiating bean of type [Inner]", e),
            )

        private val typedCases: List<Case> =
            listOf(
                Case(
                    name = "config error",
                    thrown = { ConfigErrorException("config message") },
                    failureType = FailureType.CONFIG_ERROR,
                    message = "config message",
                    reported = ConfigErrorException::class.java,
                ),
                Case(
                    name = "transient error",
                    thrown = { TransientErrorException("transient message") },
                    failureType = FailureType.TRANSIENT_ERROR,
                    message = "transient message",
                    reported = TransientErrorException::class.java,
                ),
                Case(
                    name = "system error",
                    thrown = { SystemErrorException("system message") },
                    failureType = FailureType.SYSTEM_ERROR,
                    message = "system message",
                    reported = SystemErrorException::class.java,
                ),
                Case(
                    name = "transient error with a cause",
                    thrown = {
                        TransientErrorException(
                            "transient message",
                            SocketTimeoutException("Connect timed out"),
                        )
                    },
                    failureType = FailureType.TRANSIENT_ERROR,
                    message = "transient message",
                    reported = TransientErrorException::class.java,
                ),
                // The outermost connector error is the one that gets reported, as the default
                // exception classifier does for a failure while the operation executes.
                Case(
                    name = "config error caused by a transient error",
                    thrown = {
                        ConfigErrorException(
                            "config message",
                            TransientErrorException("transient message"),
                        )
                    },
                    failureType = FailureType.CONFIG_ERROR,
                    message = "config message",
                    reported = ConfigErrorException::class.java,
                ),
                Case(
                    name = "transient error caused by a config error",
                    thrown = {
                        TransientErrorException(
                            "transient message",
                            ConfigErrorException("config message"),
                        )
                    },
                    failureType = FailureType.TRANSIENT_ERROR,
                    message = "transient message",
                    reported = TransientErrorException::class.java,
                ),
                // An exception which is not a connector error does not hide the one it wraps.
                Case(
                    name = "system error inside a plain exception",
                    thrown = {
                        IllegalStateException("wrapped", SystemErrorException("system message"))
                    },
                    failureType = FailureType.SYSTEM_ERROR,
                    message = "system message",
                    reported = SystemErrorException::class.java,
                ),
            )

        private val plainCase =
            Case(
                name = "plain exception",
                thrown = { RuntimeException("plain message") },
                failureType = FailureType.CONFIG_ERROR,
                message = GENERIC_MESSAGE,
                reported = ConfigErrorException::class.java,
                checkMessage = null,
            )

        private val cases: List<Case> =
            (typedCases + plainCase).flatMap { case: Case ->
                listOf(
                    case,
                    case.copy(
                        name = "${case.name}, inside injection errors",
                        thrown = { injectionErrors(case.thrown()) },
                    ),
                )
            }

        private val operations: Map<String, List<String>> =
            mapOf(
                "source" to listOf("spec", "discover", "read"),
                "destination" to listOf("spec", "discover", "write"),
            )

        @JvmStatic
        fun anyOperationButCheck(): Stream<Arguments> =
            operations
                .flatMap { (connectorType: String, ops: List<String>) ->
                    ops.flatMap { op: String ->
                        cases.map { case: Case -> Arguments.of(connectorType, op, case) }
                    }
                }
                .stream()

        @JvmStatic
        fun check(): Stream<Arguments> =
            operations.keys
                .flatMap { connectorType: String ->
                    cases.map { case: Case -> Arguments.of(connectorType, case) }
                }
                .stream()
    }
}

/** Carries what [FailingBean] throws; each test case defines this bean. */
class InitializationFailure(val thrown: Throwable)

/** The bean whose creation fails. */
@Singleton
@Requires(env = [TEST_ENV])
class FailingBean(failure: InitializationFailure) {
    init {
        throw failure.thrown
    }
}

/** Puts one more injection level between the operation and [FailingBean]. */
@Singleton @Requires(env = [TEST_ENV]) class IntermediateBean(val failing: FailingBean)

/** Makes the real spec operation depend on [FailingBean]. */
@Singleton
@Requires(env = [TEST_ENV])
@Replaces(ConfigurationSupplierSpecificationFactory::class)
class FailingSpecificationFactory(val intermediate: IntermediateBean) : SpecificationFactory {
    override fun create(): ConnectorSpecification = throw IllegalStateException("never created")
}

/** Stands in for the operations which are not defined in this module. */
@Singleton
@Requires(env = [TEST_ENV])
@Requires(property = Operation.PROPERTY, notEquals = "spec")
class FailingOperation(val intermediate: IntermediateBean) : Operation {
    override fun execute() = throw IllegalStateException("never created")
}
