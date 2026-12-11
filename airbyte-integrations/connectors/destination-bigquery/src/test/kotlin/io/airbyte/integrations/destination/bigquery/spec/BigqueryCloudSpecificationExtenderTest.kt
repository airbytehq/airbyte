/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.spec

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class BigqueryCloudSpecificationExtenderTest {
    private val destinationExtender =
        DestinationSpecificationExtender(BigquerySpecificationExtension())

    @Test
    fun `on Airbyte Cloud the service account key is required`() {
        val cloud = extend(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
        val selfManaged = extend(emptySet())

        assertEquals(required(selfManaged) + CREDENTIALS_JSON_PROPERTY, required(cloud))
    }

    @Test
    fun `on Airbyte Cloud nothing else in the specification changes`() {
        val cloud = extend(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
        val selfManaged = extend(emptySet())

        assertEquals(withoutRequired(selfManaged), withoutRequired(cloud))
        assertEquals(selfManaged.supportedDestinationSyncModes, cloud.supportedDestinationSyncModes)
        assertEquals(selfManaged.supportsIncremental, cloud.supportsIncremental)
    }

    @Test
    fun `on a self-managed deployment the specification is the destination default`() {
        val selfManaged = extend(emptySet())

        assertEquals(destinationExtender(specification()), selfManaged)
        assertFalse(CREDENTIALS_JSON_PROPERTY in required(selfManaged))
    }

    private fun extend(featureFlags: Set<FeatureFlag>): ConnectorSpecification =
        BigqueryCloudSpecificationExtender(destinationExtender, featureFlags)(specification())

    private fun specification(): ConnectorSpecification =
        ConnectorSpecification()
            .withConnectionSpecification(
                ValidatedJsonUtils.generateAirbyteJsonSchema(BigquerySpecification::class.java),
            )

    private fun required(specification: ConnectorSpecification): List<String> =
        specification.connectionSpecification["required"].map { it.asText() }

    private fun withoutRequired(specification: ConnectorSpecification): ObjectNode =
        specification.connectionSpecification.deepCopy<ObjectNode>().apply { remove("required") }
}
