/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.spec

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.cdk.spec.SpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import io.micronaut.context.annotation.Primary
import jakarta.inject.Singleton

internal const val CREDENTIALS_JSON_PROPERTY = "credentials_json"

/**
 * Marks `credentials_json` as required in the specification that Airbyte Cloud shows.
 *
 * The field is optional in [BigquerySpecification] because a self-managed deployment can give the
 * connector Google application default credentials. [BigqueryConfigurationFactory] also rejects a
 * Cloud configuration without a key, for configurations that do not go through the form.
 */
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
        val required = schema["required"] as? ArrayNode ?: schema.putArray("required")
        if (required.none { it.asText() == CREDENTIALS_JSON_PROPERTY }) {
            required.add(CREDENTIALS_JSON_PROPERTY)
        }
        return extended.withConnectionSpecification(schema)
    }
}
