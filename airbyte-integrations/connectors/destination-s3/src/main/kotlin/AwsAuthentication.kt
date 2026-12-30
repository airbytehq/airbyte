/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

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
        @get:JsonSchemaTitle("Access Key ID")
        @get:JsonPropertyDescription(
            "The access key ID to access the S3 bucket. Airbyte requires Read and Write permissions to the given bucket. Read more <a href=\"https://docs.aws.amazon.com/general/latest/gr/aws-sec-cred-types.html#access-keys-and-secret-access-keys\">here</a>.",
        )
        @get:JsonSchemaInject(
            json =
                """{"examples":["A012345678910EXAMPLE"],"airbyte_secret": true,"minLength": 1,"order": 0}""",
        )
        val accessKeyId: String?,
        @get:JsonProperty("secret_access_key", required = true)
        @get:JsonSchemaTitle("Secret Access Key")
        @get:JsonPropertyDescription(
            "The corresponding secret to the access key ID. Read more <a href=\"https://docs.aws.amazon.com/general/latest/gr/aws-sec-cred-types.html#access-keys-and-secret-access-keys\">here</a>",
        )
        @get:JsonSchemaInject(
            json =
                """{"examples":["a012345678910ABCDEFGH/AbCdEfGhEXAMPLEKEY"],"airbyte_secret": true,"minLength": 1,"order": 1}""",
        )
        val secretAccessKey: String?,
    ) : CloudAwsAuthentication

    @JsonSchemaTitle("IAM Role")
    class IamRole(
        @get:JsonProperty("role_arn", required = true)
        @get:JsonSchemaTitle("Role ARN")
        @get:JsonPropertyDescription(
            "The ARN of the AWS IAM role Airbyte assumes to access S3.",
        )
        @get:JsonSchemaInject(
            json =
                """{"examples":["arn:aws:iam::123456789:role/ExternalIdIsYourWorkspaceId"],"minLength": 1}""",
        )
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
