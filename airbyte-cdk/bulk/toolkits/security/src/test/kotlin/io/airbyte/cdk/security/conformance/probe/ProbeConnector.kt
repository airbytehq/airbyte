/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.probe

import io.airbyte.cdk.Operation
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.output.OutputConsumer
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import io.airbyte.cdk.security.policy.ConnectionSecurity
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

private val log = KotlinLogging.logger {}

/**
 * The check operation of a connector that exists in the tests only, so that `ConnectorOperations`
 * has an entry point of the CDK to run. It reads `encrypted` from its configuration, applies the
 * Cloud rule, and reports success. With `unreachable` in its configuration it fails the way a
 * connection does that the server refuses: with an error that is not a configuration error.
 */
@Singleton
@Requires(property = Operation.PROPERTY, value = "check")
class ProbeCheckOperation(
    private val outputConsumer: OutputConsumer,
    private val featureFlags: Set<FeatureFlag>,
    @Value("\${airbyte.connector.config.json}") private val config: String,
) : Operation {
    override fun execute() {
        val settings = Jsons.readTree(config)
        log.info { "Checking the host ${settings.get("host").asText()}." }
        CloudConnectionPolicy.enforce(
            ConnectionSecurity(
                encrypted = settings.get("encrypted").asBoolean(),
                tunnelled = false,
                encryptedModes = listOf("on"),
            ),
            featureFlags,
        )
        if (settings.has("unreachable")) {
            throw IllegalStateException("the probe connector cannot reach the host")
        }
        outputConsumer.accept(
            AirbyteConnectionStatus().withStatus(AirbyteConnectionStatus.Status.SUCCEEDED),
        )
    }
}

/** The configuration of the probe connector, for the operations that take one. */
class ProbeConfiguration(val host: String)

/**
 * Builds the [ProbeConfiguration] the way the configuration factory of a connector does: the Cloud
 * rule is the last statement before the configuration is returned.
 */
@Factory
class ProbeConfigurationFactory {
    @Singleton
    fun configuration(
        featureFlags: Set<FeatureFlag>,
        @Value("\${airbyte.connector.config.json}") config: String,
    ): ProbeConfiguration {
        val settings = Jsons.readTree(config)
        val configuration = ProbeConfiguration(settings.get("host").asText())
        CloudConnectionPolicy.enforce(
            ConnectionSecurity(
                encrypted = settings.get("encrypted").asBoolean(),
                tunnelled = false,
                encryptedModes = listOf("on"),
            ),
            featureFlags,
        )
        return configuration
    }
}

/**
 * The discover operation of the probe connector. It takes the configuration as a constructor
 * argument, so the configuration is built while the operation is created, as in a connector on the
 * CDK.
 */
@Singleton
@Requires(property = Operation.PROPERTY, value = "discover")
class ProbeDiscoverOperation(private val configuration: ProbeConfiguration) : Operation {
    override fun execute() {
        log.info { "Discovering on the host ${configuration.host}." }
    }
}

/** The write operation of the probe connector, which fails with an error of its own. */
@Singleton
@Requires(property = Operation.PROPERTY, value = "write")
class ProbeWriteOperation : Operation {
    override fun execute() {
        throw IllegalStateException("the probe connector cannot write")
    }
}
