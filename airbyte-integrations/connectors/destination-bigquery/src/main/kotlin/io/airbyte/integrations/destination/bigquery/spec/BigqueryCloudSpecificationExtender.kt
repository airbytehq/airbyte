/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.spec

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.cdk.spec.SpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import io.micronaut.context.annotation.Primary
import jakarta.inject.Singleton

@Singleton
@Primary
class BigqueryCloudSpecificationExtender(
    private val decorated: DestinationSpecificationExtender,
    private val featureFlags: Set<FeatureFlag>,
) : SpecificationExtender {
    override fun invoke(specification: ConnectorSpecification): ConnectorSpecification {
        val extended = decorated(specification)
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT !in featureFlags) {
            return extended
        }
        val schema = extended.connectionSpecification.deepCopy<ObjectNode>()
        val properties = schema.path("properties")
        removeAdc(properties.path("authentication"), "auth_type")
        properties.path("loading_method").path("oneOf").forEach { method ->
            removeAdc(method.path("properties").path("credential"), "credential_type")
        }
        schema.putArray("anyOf").apply {
            addObject().putArray("required").add("authentication")
            addObject().putArray("required").add("credentials_json")
        }
        return extended.withConnectionSpecification(schema)
    }

    private fun removeAdc(choice: JsonNode, discriminator: String) {
        val options = choice.path("oneOf") as? ArrayNode ?: return
        val adcIndex = options.indexOfFirst {
            it.path("properties").path(discriminator).path("const").asText() ==
                BigqueryGcsAdcSpecification.TYPE ||
                it.path("properties").path(discriminator).path("enum").any { value ->
                    value.asText() == BigqueryGcsAdcSpecification.TYPE
                }
        }
        if (adcIndex >= 0) {
            options.remove(adcIndex)
        }
    }
}
