/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.spec

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaTitle

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "authentication_type",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = AwsAuthentication.AccessKey::class, name = "access_key"),
    JsonSubTypes.Type(value = AwsAuthentication.IamRole::class, name = "iam_role"),
    JsonSubTypes.Type(value = AwsAuthentication.Default::class, name = "default"),
)
sealed interface AwsAuthentication {
    @JsonSchemaTitle("Access Key")
    class AccessKey(
        @get:JsonProperty("access_key_id", required = true)
        @get:JsonSchemaTitle("AWS Access Key ID")
        @get:JsonPropertyDescription(
            "The access key ID with permissions for S3 and, if selected, AWS Glue.",
        )
        @get:JsonSchemaInject(json = """{"airbyte_secret": true, "minLength": 1, "order": 0}""")
        val accessKeyId: String?,
        @get:JsonProperty("secret_access_key", required = true)
        @get:JsonSchemaTitle("AWS Secret Access Key")
        @get:JsonPropertyDescription("The secret access key paired with the AWS Access Key ID.")
        @get:JsonSchemaInject(json = """{"airbyte_secret": true, "minLength": 1, "order": 1}""")
        val secretAccessKey: String?,
    ) : CloudAwsAuthentication

    @JsonSchemaTitle("IAM Role")
    class IamRole(
        @get:JsonProperty("role_arn", required = true)
        @get:JsonSchemaTitle("Role ARN")
        @get:JsonPropertyDescription(
            "The ARN of the AWS IAM role Airbyte assumes to access S3 and Glue. Requires the Glue catalog.",
        )
        @get:JsonSchemaInject(json = """{"minLength": 1}""")
        val roleArn: String?,
    ) : CloudAwsAuthentication

    @JsonSchemaTitle("Default AWS Credentials") class Default : AwsAuthentication
}

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "authentication_type",
)
@JsonSubTypes(
    JsonSubTypes.Type(value = AwsAuthentication.AccessKey::class, name = "access_key"),
    JsonSubTypes.Type(value = AwsAuthentication.IamRole::class, name = "iam_role"),
)
sealed interface CloudAwsAuthentication : AwsAuthentication
