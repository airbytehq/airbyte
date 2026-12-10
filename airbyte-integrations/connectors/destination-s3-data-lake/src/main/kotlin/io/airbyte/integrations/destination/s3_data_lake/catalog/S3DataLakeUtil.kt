/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.catalog

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.DestinationStream
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.command.iceberg.parquet.GlueCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.IcebergCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.NessieCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.PolarisCatalogConfiguration
import io.airbyte.cdk.load.command.iceberg.parquet.RestCatalogConfiguration
import io.airbyte.cdk.load.toolkits.iceberg.parquet.io.IcebergUtil
import io.airbyte.integrations.destination.s3_data_lake.spec.S3DataLakeConfiguration
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.inject.Singleton
import org.apache.iceberg.CatalogProperties
import org.apache.iceberg.CatalogProperties.URI
import org.apache.iceberg.CatalogUtil
import org.apache.iceberg.CatalogUtil.ICEBERG_CATALOG_TYPE_GLUE
import org.apache.iceberg.CatalogUtil.ICEBERG_CATALOG_TYPE_NESSIE
import org.apache.iceberg.CatalogUtil.ICEBERG_CATALOG_TYPE_REST
import org.apache.iceberg.aws.AwsClientProperties
import org.apache.iceberg.aws.AwsProperties
import org.apache.iceberg.aws.s3.S3FileIO
import org.apache.iceberg.aws.s3.S3FileIOProperties
import org.apache.iceberg.catalog.Catalog
import org.apache.iceberg.rest.auth.OAuth2Properties.CREDENTIAL
import org.apache.iceberg.rest.auth.OAuth2Properties.OAUTH2_SERVER_URI
import org.apache.iceberg.rest.auth.OAuth2Properties.SCOPE
import org.projectnessie.client.NessieConfigConstants

private const val AWS_REGION = "aws.region"

private val logger = KotlinLogging.logger {}

/**
 * Collection of Iceberg related utilities.
 *
 * @param assumeRoleCredentials is a temporary fix to allow us to run the integrations tests. This
 *   will be removed when we change all of this to use Micronaut
 */
@Singleton
class S3DataLakeUtil(
    private val icebergUtil: IcebergUtil,
    private val assumeRoleCredentials: AwsAssumeRoleCredentials?,
    private val featureFlags: Set<FeatureFlag> = emptySet(),
) {
    /** Filters out any entry from the map that has a null value */
    fun <K, V : Any> mapOfNotNull(vararg pairs: Pair<K, V?>): Map<K, V> =
        pairs.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

    fun createCatalog(catalogName: String, properties: Map<String, String>): Catalog =
        if (
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags &&
                properties[CatalogUtil.ICEBERG_CATALOG_TYPE] == ICEBERG_CATALOG_TYPE_REST
        ) {
            PinnedS3RestCatalog().apply { initialize(catalogName, properties) }
        } else {
            icebergUtil.createCatalog(catalogName, properties)
        }

    fun createNamespaceWithGlueHandling(
        streamDescriptor: DestinationStream.Descriptor,
        catalog: Catalog,
    ) {
        try {
            icebergUtil.createNamespace(streamDescriptor, catalog)
        } catch (e: ConcurrentModificationException) {
            // glue catalog throws its own special exception
            logger.info {
                "Namespace '${streamDescriptor.namespace}' was likely created by another thread during parallel operations."
            }
        }
    }

    /**
     * Creates the Iceberg [Catalog] configuration properties from the destination's configuration.
     *
     * @param config The destination's configuration
     * @return The Iceberg [Catalog] configuration properties.
     */
    fun toCatalogProperties(config: S3DataLakeConfiguration): Map<String, String> {
        val icebergCatalogConfig = config.icebergCatalogConfiguration
        val catalogConfig = icebergCatalogConfig.catalogConfiguration
        val region = config.s3BucketConfiguration.s3BucketRegion

        // Build base S3 properties
        val s3Properties = buildS3Properties(config, icebergCatalogConfig)

        return when (catalogConfig) {
            is NessieCatalogConfiguration -> {
                // Set AWS region as system property
                if (region != null) {
                    System.setProperty(AWS_REGION, region)
                }
                buildNessieProperties(config, catalogConfig, s3Properties)
            }
            is GlueCatalogConfiguration ->
                buildGlueProperties(config, catalogConfig, icebergCatalogConfig, region)
            is RestCatalogConfiguration -> {
                //                System.setProperty(AWS_REGION, region)
                buildRestProperties(config, catalogConfig, s3Properties, region)
            }
            is PolarisCatalogConfiguration -> {
                buildPolarisProperties(config, catalogConfig, s3Properties, region)
            }
        }
    }

    // TODO this + nessie probably belong in base CDK toolkit
    private fun buildRestProperties(
        config: S3DataLakeConfiguration,
        catalogConfig: RestCatalogConfiguration,
        s3Properties: Map<String, String>,
        region: String?,
    ): Map<String, String> {
        val awsAccessKeyId =
            requireNotNull(config.awsAccessKeyConfiguration.accessKeyId) {
                "AWS Access Key ID is required for Rest configuration"
            }
        val awsSecretAccessKey =
            requireNotNull(config.awsAccessKeyConfiguration.secretAccessKey) {
                "AWS Secret Access Key is required for Rest configuration"
            }

        val restProperties =
            mapOfNotNull(
                CatalogUtil.ICEBERG_CATALOG_TYPE to ICEBERG_CATALOG_TYPE_REST,
                AwsClientProperties.CLIENT_REGION to region,
                URI to catalogConfig.serverUri,
                S3FileIOProperties.ACCESS_KEY_ID to awsAccessKeyId,
                S3FileIOProperties.SECRET_ACCESS_KEY to awsSecretAccessKey,
            )

        return restProperties + s3Properties
    }

    private fun buildPolarisProperties(
        config: S3DataLakeConfiguration,
        catalogConfig: PolarisCatalogConfiguration,
        s3Properties: Map<String, String>,
        region: String?,
    ): Map<String, String> {
        val awsAccessKeyId =
            requireNotNull(config.awsAccessKeyConfiguration.accessKeyId) {
                "AWS Access Key ID is required for Polaris configuration"
            }
        val awsSecretAccessKey =
            requireNotNull(config.awsAccessKeyConfiguration.secretAccessKey) {
                "AWS Secret Access Key is required for Polaris configuration"
            }

        val credential =
            "${requireNotNull(catalogConfig.clientId)}:${requireNotNull(catalogConfig.clientSecret)}"
        val restProperties =
            mapOfNotNull(
                CatalogUtil.ICEBERG_CATALOG_TYPE to ICEBERG_CATALOG_TYPE_REST,
                AwsClientProperties.CLIENT_REGION to region,
                URI to catalogConfig.serverUri,
                CREDENTIAL to credential,
                SCOPE to catalogConfig.scope,
                OAUTH2_SERVER_URI to catalogConfig.oauth2ServerUri,
                CatalogProperties.WAREHOUSE_LOCATION to catalogConfig.catalogName,
                S3FileIOProperties.ACCESS_KEY_ID to awsAccessKeyId,
                S3FileIOProperties.SECRET_ACCESS_KEY to awsSecretAccessKey,
            )

        return restProperties +
            s3Properties.filterKeys { it != CatalogProperties.WAREHOUSE_LOCATION }
    }

    private fun buildS3Properties(
        config: S3DataLakeConfiguration,
        icebergCatalogConfig: IcebergCatalogConfiguration,
    ): Map<String, String> {
        return buildMap {
            put(CatalogProperties.FILE_IO_IMPL, S3FileIO::class.java.name)
            put(S3FileIOProperties.PATH_STYLE_ACCESS, "true")
            put(CatalogProperties.WAREHOUSE_LOCATION, icebergCatalogConfig.warehouseLocation)

            // Add optional S3 endpoint if provided
            config.s3BucketConfiguration.s3Endpoint?.let { endpoint ->
                put(S3FileIOProperties.ENDPOINT, endpoint)
            }
        }
    }

    private fun buildNessieProperties(
        config: S3DataLakeConfiguration,
        catalogConfig: NessieCatalogConfiguration,
        s3Properties: Map<String, String>,
    ): Map<String, String> {
        val credentials = config.awsAccessKeyConfiguration
        if (
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags &&
                (credentials.accessKeyId.isNullOrBlank() ||
                    credentials.secretAccessKey.isNullOrBlank())
        ) {
            throw ConfigErrorException(
                "The Nessie catalog requires AWS access keys for S3. Enter both the AWS Access Key ID and AWS Secret Access Key.",
            )
        }

        val awsAccessKeyId =
            requireNotNull(credentials.accessKeyId) {
                "AWS Access Key ID is required for Nessie configuration"
            }
        val awsSecretAccessKey =
            requireNotNull(credentials.secretAccessKey) {
                "AWS Secret Access Key is required for Nessie configuration"
            }

        val nessieProperties =
            mapOfNotNull(
                CatalogUtil.ICEBERG_CATALOG_TYPE to ICEBERG_CATALOG_TYPE_NESSIE,
                URI to catalogConfig.serverUri,
                NessieConfigConstants.CONF_NESSIE_REF to
                    config.icebergCatalogConfiguration.mainBranchName,
                S3FileIOProperties.ACCESS_KEY_ID to awsAccessKeyId,
                S3FileIOProperties.SECRET_ACCESS_KEY to awsSecretAccessKey,
            )

        val authTokenProperties = buildMap {
            // Add optional Nessie authentication if provided
            catalogConfig.accessToken?.let { token ->
                put(NessieConfigConstants.CONF_NESSIE_AUTH_TYPE, "BEARER")
                put(NessieConfigConstants.CONF_NESSIE_AUTH_TOKEN, token)
            }
        }

        return nessieProperties + s3Properties + authTokenProperties
    }

    private fun buildGlueProperties(
        config: S3DataLakeConfiguration,
        catalogConfig: GlueCatalogConfiguration,
        icebergCatalogConfig: IcebergCatalogConfiguration,
        region: String?,
    ): Map<String, String> {
        val baseGlueProperties =
            mapOfNotNull(
                CatalogUtil.ICEBERG_CATALOG_TYPE to ICEBERG_CATALOG_TYPE_GLUE,
                CatalogProperties.WAREHOUSE_LOCATION to icebergCatalogConfig.warehouseLocation,
                AwsProperties.GLUE_CATALOG_ID to catalogConfig.glueId,
                AwsClientProperties.CLIENT_REGION to region,
            )

        val roleArn = catalogConfig.awsArnRoleConfiguration.roleArn
        val clientProperties =
            if (!roleArn.isNullOrBlank()) {
                buildRoleBasedClientProperties(roleArn, config)
            } else {
                buildKeyBasedClientProperties(config)
            }

        return baseGlueProperties + clientProperties
    }

    private fun buildRoleBasedClientProperties(
        roleArn: String,
        config: S3DataLakeConfiguration,
    ): Map<String, String> {
        val region = config.s3BucketConfiguration.s3BucketRegion
        if (
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags &&
                (assumeRoleCredentials == null ||
                    assumeRoleCredentials.accessKey.isBlank() ||
                    assumeRoleCredentials.secretKey.isBlank() ||
                    assumeRoleCredentials.externalId.isBlank())
        ) {
            throw ConfigErrorException(
                "IAM Role authentication is unavailable on Airbyte Cloud. Use AWS access keys or contact Airbyte support.",
            )
        }
        val (accessKeyId, secretAccessKey, externalId) =
            if (assumeRoleCredentials != null) {
                Triple(
                    assumeRoleCredentials.accessKey,
                    assumeRoleCredentials.secretKey,
                    assumeRoleCredentials.externalId,
                )
            } else {
                throw IllegalStateException(
                    "Cannot assume role without system-provided credentials",
                )
            }

        return mapOfNotNull(
            // Note: no explicit credentials, whether on AwsProperties.REST_ACCESS_KEY_ID, or on
            // S3FileIOProperties.ACCESS_KEY_ID.
            // If you set S3FileIOProperties.ACCESS_KEY_ID, it causes the iceberg SDK to use those
            // credentials
            // _instead_ of the explicit GlueCredentialsProvider.
            // Note that we are _not_ setting any of the AwsProperties.CLIENT_ASSUME_ROLE_XYZ
            // properties - this is because we're manually handling the assume role stuff within
            // GlueCredentialsProvider.
            // And we're doing it ourselves because the built-in handling (i.e. setting
            // `AwsProperties.CLIENT_FACTORY to AssumeRoleAwsClientFactory::class.java.name`)
            // has some bad behavior (there's no way to actually set the bootstrap credentials
            // on the STS client, so you have to do a
            // `System.setProperty(access key, secret key, external ID)`)
            AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER to
                GlueCredentialsProvider::class.java.name,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$AWS_CREDENTIALS_MODE" to
                AWS_CREDENTIALS_MODE_ASSUME_ROLE,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$ACCESS_KEY_ID" to accessKeyId,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$SECRET_ACCESS_KEY" to
                secretAccessKey,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$ASSUME_ROLE_ARN" to roleArn,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$ASSUME_ROLE_EXTERNAL_ID" to
                externalId,
            "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$ASSUME_ROLE_REGION" to region,
        )
    }

    private fun buildKeyBasedClientProperties(
        config: S3DataLakeConfiguration,
    ): Map<String, String> {
        val clientCredentialsProviderPrefix = "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}."

        val properties =
            mapOfNotNull(
                AwsClientProperties.CLIENT_REGION to config.s3BucketConfiguration.s3BucketRegion,
                AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER to
                    GlueCredentialsProvider::class.java.name,
                "${AwsClientProperties.CLIENT_CREDENTIALS_PROVIDER}.$AWS_CREDENTIALS_MODE" to
                    AWS_CREDENTIALS_MODE_STATIC_CREDS,
            )

        // If we don't have explicit S3 creds, fall back to the default creds provider chain.
        // For example, this should allow us to use AWS instance profiles.
        val awsAccessKeyId = config.awsAccessKeyConfiguration.accessKeyId
        val awsSecretAccessKey = config.awsAccessKeyConfiguration.secretAccessKey
        if (
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags &&
                (awsAccessKeyId.isNullOrBlank() || awsSecretAccessKey.isNullOrBlank())
        ) {
            throw ConfigErrorException(
                "The Glue catalog requires AWS credentials on Airbyte Cloud. Enter both the AWS Access Key ID and AWS Secret Access Key, or set the Role ARN.",
            )
        }
        val credentialProperties =
            if (awsAccessKeyId != null && awsSecretAccessKey != null) {
                mapOf(
                    S3FileIOProperties.ACCESS_KEY_ID to awsAccessKeyId,
                    S3FileIOProperties.SECRET_ACCESS_KEY to awsSecretAccessKey,
                    "${clientCredentialsProviderPrefix}${ACCESS_KEY_ID}" to awsAccessKeyId,
                    "${clientCredentialsProviderPrefix}${SECRET_ACCESS_KEY}" to awsSecretAccessKey,
                )
            } else {
                emptyMap()
            }

        return properties + credentialProperties
    }
}
