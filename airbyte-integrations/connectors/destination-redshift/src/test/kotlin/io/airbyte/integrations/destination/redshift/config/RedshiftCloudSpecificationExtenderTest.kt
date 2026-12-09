/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RedshiftCloudSpecificationExtenderTest {
    private val destinationExtender =
        DestinationSpecificationExtender(RedshiftSpecificationExtension())

    @Test
    fun `on Airbyte Cloud the S3 access key pair is required`() {
        val cloud = uploadingMethod(extend(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)))
        val selfManaged = uploadingMethod(extend(emptySet()))

        assertEquals(
            required(selfManaged) + ACCESS_KEY_ID_PROPERTY + SECRET_ACCESS_KEY_PROPERTY,
            required(cloud),
        )
    }

    @Test
    fun `on Airbyte Cloud the IAM role for COPY is not offered`() {
        val cloud = uploadingMethod(extend(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)))
        val selfManaged = uploadingMethod(extend(emptySet()))

        assertTrue(selfManaged["properties"].has(IAM_ROLE_ARN_PROPERTY))
        assertFalse(cloud["properties"].has(IAM_ROLE_ARN_PROPERTY))
    }

    @Test
    fun `on Airbyte Cloud nothing else in the specification changes`() {
        val cloud = extend(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
        val selfManaged = extend(emptySet())

        assertEquals(withoutCloudChanges(selfManaged), withoutCloudChanges(cloud))
        assertEquals(selfManaged.supportedDestinationSyncModes, cloud.supportedDestinationSyncModes)
        assertEquals(selfManaged.supportsIncremental, cloud.supportsIncremental)
    }

    @Test
    fun `on a self-managed deployment the specification is the destination default`() {
        assertEquals(destinationExtender(specification()), extend(emptySet()))
    }

    private fun extend(featureFlags: Set<FeatureFlag>): ConnectorSpecification =
        RedshiftCloudSpecificationExtender(destinationExtender, featureFlags)(specification())

    private fun specification(): ConnectorSpecification =
        ConnectorSpecification()
            .withConnectionSpecification(
                ValidatedJsonUtils.generateAirbyteJsonSchema(RedshiftSpecification::class.java),
            )

    private fun uploadingMethod(specification: ConnectorSpecification): JsonNode =
        specification.connectionSpecification["properties"][UPLOADING_METHOD_PROPERTY]

    private fun required(uploadingMethod: JsonNode): List<String> =
        uploadingMethod["required"].map { it.asText() }

    /** The specification without the two parts that the Cloud extender changes. */
    private fun withoutCloudChanges(specification: ConnectorSpecification): ObjectNode =
        specification.connectionSpecification.deepCopy<ObjectNode>().apply {
            val uploadingMethod = this["properties"][UPLOADING_METHOD_PROPERTY] as ObjectNode
            uploadingMethod.remove("required")
            (uploadingMethod["properties"] as ObjectNode).remove(IAM_ROLE_ARN_PROPERTY)
        }
}
