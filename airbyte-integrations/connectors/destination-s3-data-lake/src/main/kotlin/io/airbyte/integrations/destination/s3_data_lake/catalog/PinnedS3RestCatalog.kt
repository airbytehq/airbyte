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
        RESTSessionCatalog(clientBuilder) { _, _ ->
            ExplicitS3FileIO().apply { initialize(localFileIoProperties) }
        }

    private class ExplicitS3FileIO : S3FileIO() {
        override fun setCredentials(credentials: List<StorageCredential>) = Unit
    }

    companion object {
        private val fileIoKeys =
            setOf(
                S3FileIOProperties.ACCESS_KEY_ID,
                S3FileIOProperties.SECRET_ACCESS_KEY,
                S3FileIOProperties.ENDPOINT,
                S3FileIOProperties.PATH_STYLE_ACCESS,
                AwsClientProperties.CLIENT_REGION,
            )

        internal fun pinnedFileIoProperties(props: Map<String, String>): Map<String, String> {
            if (
                props[S3FileIOProperties.ACCESS_KEY_ID].isNullOrBlank() ||
                    props[S3FileIOProperties.SECRET_ACCESS_KEY].isNullOrBlank()
            ) {
                throw ConfigErrorException(
                    "S3 Data Lake requires AWS credentials for REST and Polaris catalogs on Airbyte Cloud. Enter both an AWS Access Key ID and an AWS Secret Access Key.",
                )
            }
            return props.filterKeys { it in fileIoKeys }
        }
    }
}
