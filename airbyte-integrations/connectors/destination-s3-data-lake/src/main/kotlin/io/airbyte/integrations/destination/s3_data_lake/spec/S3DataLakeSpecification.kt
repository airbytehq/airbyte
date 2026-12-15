/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.spec

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaDescription
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaTitle
import io.airbyte.cdk.command.AIRBYTE_CLOUD_ENV
import io.airbyte.cdk.command.ConfigurationSpecification
import io.airbyte.cdk.load.command.aws.AWSAccessKeySpecification
import io.airbyte.cdk.load.command.iceberg.parquet.CatalogType
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogSpecification
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogSpecifications
import io.airbyte.cdk.load.spec.DestinationSpecificationExtender
import io.airbyte.cdk.load.spec.DestinationSpecificationExtension
import io.airbyte.cdk.spec.SpecificationExtender
import io.airbyte.protocol.models.v0.ConnectorSpecification
import io.airbyte.protocol.models.v0.DestinationSyncMode
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton

sealed class S3DataLakeSpecification :
    ConfigurationSpecification(),
    AWSAccessKeySpecification,
    S3BucketSpecification,
    IcebergCatalogSpecifications {

    @get:JsonSchemaTitle("AWS Access Key ID")
    @get:JsonPropertyDescription(
        "The AWS Access Key ID with permissions for S3 and Glue operations.",
    )
    @get:JsonSchemaInject(json = """{"airbyte_secret": true, "airbyte_hidden": true}""")
    override val accessKeyId: String? = null

    @get:JsonSchemaTitle("AWS Secret Access Key")
    @get:JsonPropertyDescription(
        "The AWS Secret Access Key paired with the Access Key ID for AWS authentication.",
    )
    @get:JsonSchemaInject(json = """{"airbyte_secret": true, "airbyte_hidden": true}""")
    override val secretAccessKey: String? = null

    @get:JsonSchemaTitle("S3 Bucket Name")
    @get:JsonPropertyDescription("The name of the S3 bucket that will host the Iceberg data.")
    @get:JsonSchemaInject(json = """{"always_show": true,"order":0}""")
    override val s3BucketName: String = ""

    @get:JsonSchemaInject(json = """{"always_show": true,"examples":["us-east-1"], "order":1}""")
    override val s3BucketRegion: S3BucketRegion = S3BucketRegion.NO_REGION

    @get:JsonSchemaInject(json = """{"order":2}""") override val s3Endpoint: String? = null

    @get:JsonSchemaDescription(
        """The root location of the data warehouse used by the Iceberg catalog. Typically includes a bucket name and path within that bucket. For AWS Glue and Nessie, must include the storage protocol (such as "s3://" for Amazon S3).""",
    )
    @get:JsonSchemaInject(
        json =
            """
                {
                    "examples": ["s3://your-bucket/path/to/store/files/in"],
                    "always_show": true,
                    "order":3
                }
            """,
    )
    override val warehouseLocation: String = ""

    @get:JsonSchemaInject(json = """{"airbyte_hidden": true}""")
    override val mainBranchName: String = DEFAULT_MAIN_BRANCH

    @get:JsonProperty("aws_authentication")
    @get:JsonSchemaTitle("AWS Authentication")
    @get:JsonPropertyDescription(
        "The credentials Airbyte uses for S3 and, when selected, AWS Glue.",
    )
    @get:JsonSchemaInject(json = """{"always_show": true,"order":4}""")
    abstract val awsAuthentication: AwsAuthentication?

    @get:JsonSchemaInject(json = """{"always_show": true,"order":5}""")
    override val catalogType: CatalogType = GlueCatalogSpecification(glueId = "", databaseName = "")

    @get:JsonSchemaTitle("Flush Batch Size (MB)")
    @get:JsonPropertyDescription(
        "The approximate size in megabytes of each batch of data written to Iceberg. " +
            "Smaller values flush more frequently, improving data freshness and reducing data loss on failure, " +
            "but will create more small files that require compaction. " +
            "Must be between 1 and 500 MB. Default is 200 MB.",
    )
    @get:JsonProperty("flush_batch_size_mb", required = false)
    @get:JsonSchemaInject(
        json = """{"examples":[200], "default": 200, "order": 8, "airbyte_hidden": true}""",
    )
    val flushBatchSizeMb: Long? = null

    @get:JsonSchemaTitle("Normalize Column Names")
    @get:JsonPropertyDescription(
        "Lowercases column names and replaces non-alphanumeric characters with underscores " +
            "before writing to Iceberg (e.g. \"Foo.Bar\" -> \"foo_bar\"). " +
            "Enable this when downstream query engines cannot handle mixed-case or " +
            "special-character column names. " +
            "IMPORTANT: toggling this on existing synced streams requires clearing the " +
            "stream data and running a full refresh.",
    )
    @get:JsonProperty("normalize_column_names", required = false)
    @get:JsonSchemaInject(json = """{"default": false, "order": 9}""")
    val normalizeColumnNames: Boolean? = null
}

@Singleton
@Requires(notEnv = [AIRBYTE_CLOUD_ENV])
@JsonSchemaTitle("Iceberg V2 Destination Specification")
@JsonSchemaDescription("Configures S3 storage, AWS authentication, and an Iceberg catalog.")
class S3DataLakeSpecificationOss : S3DataLakeSpecification() {
    override val awsAuthentication: AwsAuthentication? = null
}

@Singleton
@Requires(env = [AIRBYTE_CLOUD_ENV])
@JsonSchemaTitle("Iceberg V2 Destination Specification")
@JsonSchemaDescription("Configures S3 storage, AWS authentication, and an Iceberg catalog.")
class S3DataLakeSpecificationCloud : S3DataLakeSpecification() {
    override val awsAuthentication: CloudAwsAuthentication? = null
}

@Singleton
@Requires(env = ["destination"])
@Replaces(DestinationSpecificationExtender::class)
class S3DataLakeSpecificationExtender(
    extension: DestinationSpecificationExtension,
) : SpecificationExtender {
    private val delegate = DestinationSpecificationExtender(extension)

    override fun invoke(specification: ConnectorSpecification): ConnectorSpecification {
        val schema = specification.connectionSpecification
        val requiredProperties = schema["required"] as ArrayNode
        requiredProperties.remove(
            requiredProperties.indexOfFirst { it.asText() == "main_branch_name" },
        )
        val properties = schema["properties"]
        val catalogs = properties["catalog_type"]["oneOf"] as ArrayNode
        val catalogsByType = catalogs.associateBy {
            it["properties"]["catalog_type"]["enum"].single().asText()
        }
        val glue = catalogsByType.getValue("GLUE")
        (glue["properties"]["role_arn"] as ObjectNode).put("airbyte_hidden", true)
        catalogs.removeAll()
        catalogs.addAll(listOf("GLUE", "NESSIE", "POLARIS", "REST").map(catalogsByType::getValue))

        return delegate(specification)
    }
}

@Singleton
class S3DataLakeSpecificationExtension : DestinationSpecificationExtension {
    override val supportedSyncModes =
        listOf(
            DestinationSyncMode.OVERWRITE,
            DestinationSyncMode.APPEND,
            DestinationSyncMode.APPEND_DEDUP,
        )
    override val supportsIncremental = true
}
