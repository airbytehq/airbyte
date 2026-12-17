/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.config

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.cdk.spec.SpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import io.micronaut.context.annotation.Primary
import jakarta.inject.Singleton

internal const val UPLOADING_METHOD_PROPERTY = "uploading_method"
internal const val ACCESS_KEY_ID_PROPERTY = "access_key_id"
internal const val SECRET_ACCESS_KEY_PROPERTY = "secret_access_key"
internal const val IAM_ROLE_ARN_PROPERTY = "iam_role_arn"

/**
 * Makes the S3 staging access key pair required in the specification that Airbyte Cloud shows, and
 * removes `iam_role_arn` from it.
 *
 * Without a key pair, the S3 client uses the AWS default credential chain, which only a
 * self-managed deployment provides to the connector, and `iam_role_arn` only applies without a key
 * pair. [RedshiftConfigurationFactory] also rejects a Cloud configuration without a key pair, for
 * configurations that do not go through the form.
 */
@Singleton
@Primary
class RedshiftCloudSpecificationExtender(
    private val decorated: DestinationSpecificationExtender,
    private val featureFlags: Set<FeatureFlag>,
) : SpecificationExtender {
    override fun invoke(specification: ConnectorSpecification): ConnectorSpecification {
        val extended = decorated(specification)
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT !in featureFlags) {
            return extended
        }
        val schema = extended.connectionSpecification.deepCopy<ObjectNode>()
        val uploadingMethod = schema["properties"][UPLOADING_METHOD_PROPERTY] as ObjectNode
        (uploadingMethod["properties"] as ObjectNode).remove(IAM_ROLE_ARN_PROPERTY)
        val required =
            uploadingMethod["required"] as? ArrayNode ?: uploadingMethod.putArray("required")
        for (property in listOf(ACCESS_KEY_ID_PROPERTY, SECRET_ACCESS_KEY_PROPERTY)) {
            if (required.none { it.asText() == property }) {
                required.add(property)
            }
        }
        return extended.withConnectionSpecification(schema)
    }
}
