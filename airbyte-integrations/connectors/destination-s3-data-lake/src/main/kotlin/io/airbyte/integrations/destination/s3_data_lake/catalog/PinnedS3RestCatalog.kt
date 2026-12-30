/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.catalog

import io.airbyte.cdk.ConfigErrorException
import java.util.function.Function
import org.apache.hadoop.conf.Configuration
import org.apache.iceberg.aws.AwsClientProperties
import org.apache.iceberg.aws.s3.S3FileIO
import org.apache.iceberg.aws.s3.S3FileIOProperties
import org.apache.iceberg.io.StorageCredential
import org.apache.iceberg.rest.RESTCatalog
import org.apache.iceberg.rest.RESTClient
import org.apache.iceberg.rest.RESTSessionCatalog

internal class PinnedS3RestCatalog : RESTCatalog() {
    private lateinit var localFileIoProperties: Map<String, String>

    override fun initialize(name: String, props: Map<String, String>) {
        localFileIoProperties = pinnedFileIoProperties(props)
        setConf(Configuration())
        super.initialize(name, props)
    }

    override fun newSessionCatalog(clientBuilder: Function<Map<String, String>, RESTClient>) =
        RESTSessionCatalog(clientBuilder) { _, mergedProperties ->
            val s3Options = mergedProperties.filterKeys(::isServerS3Option)
            ExplicitS3FileIO().apply { initialize(s3Options + localFileIoProperties) }
        }

    private class ExplicitS3FileIO : S3FileIO() {
        override fun setCredentials(credentials: List<StorageCredential>) = Unit
    }

    companion object {
        private val localFileIoKeys =
            setOf(
                S3FileIOProperties.ACCESS_KEY_ID,
                S3FileIOProperties.SECRET_ACCESS_KEY,
                S3FileIOProperties.ENDPOINT,
                S3FileIOProperties.PATH_STYLE_ACCESS,
                AwsClientProperties.CLIENT_REGION,
            )

        private val blockedServerS3Keys =
            localFileIoKeys +
                setOf(
                    S3FileIOProperties.SESSION_TOKEN,
                    S3FileIOProperties.SESSION_TOKEN_EXPIRES_AT_MS,
                    S3FileIOProperties.CLIENT_FACTORY,
                    S3FileIOProperties.REMOTE_SIGNING_ENABLED,
                    S3FileIOProperties.USE_ARN_REGION_ENABLED,
                    S3FileIOProperties.CROSS_REGION_ACCESS_ENABLED,
                    S3FileIOProperties.ACCELERATION_ENABLED,
                    S3FileIOProperties.DUALSTACK_ENABLED,
                    S3FileIOProperties.STAGING_DIRECTORY,
                )

        private val serverS3AclKey =
            Regex("""s3\.(?:write\.)?(?:x-amz-)?(?:acl|canned-acl|grants?)(?:[.-].*)?""")

        private fun isServerS3Option(key: String): Boolean =
            key.startsWith("s3.") &&
                key !in blockedServerS3Keys &&
                !serverS3AclKey.matches(key) &&
                !key.startsWith("s3.access-grants.") &&
                !key.startsWith(S3FileIOProperties.ACCESS_POINTS_PREFIX)

        internal fun pinnedFileIoProperties(props: Map<String, String>): Map<String, String> {
            if (
                props[S3FileIOProperties.ACCESS_KEY_ID].isNullOrBlank() ||
                    props[S3FileIOProperties.SECRET_ACCESS_KEY].isNullOrBlank()
            ) {
                throw ConfigErrorException(
                    "S3 Data Lake requires AWS credentials for REST and Polaris catalogs on Airbyte Cloud. Enter both an AWS Access Key ID and an AWS Secret Access Key.",
                )
            }
            return props.filterKeys { it in localFileIoKeys }
        }
    }
}
