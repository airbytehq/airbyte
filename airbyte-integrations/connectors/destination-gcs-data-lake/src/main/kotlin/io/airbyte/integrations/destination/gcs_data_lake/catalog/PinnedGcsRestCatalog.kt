/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.gcs_data_lake.catalog

import io.airbyte.cdk.ConfigErrorException
import java.util.function.Function
import org.apache.hadoop.conf.Configuration
import org.apache.iceberg.gcp.GCPProperties
import org.apache.iceberg.gcp.gcs.GCSFileIO
import org.apache.iceberg.io.StorageCredential
import org.apache.iceberg.rest.RESTCatalog
import org.apache.iceberg.rest.RESTClient
import org.apache.iceberg.rest.RESTSessionCatalog

/**
 * REST catalog whose GCS FileIO is built only from the connector's own properties, so config sent
 * by the catalog server cannot change or remove the credentials GCS uses.
 */
internal class PinnedGcsRestCatalog : RESTCatalog() {
    private lateinit var localFileIoProperties: Map<String, String>

    override fun initialize(name: String, props: Map<String, String>) {
        localFileIoProperties = pinnedFileIoProperties(props)
        setConf(Configuration())
        super.initialize(name, props)
    }

    override fun newSessionCatalog(clientBuilder: Function<Map<String, String>, RESTClient>) =
        RESTSessionCatalog(clientBuilder) { _, _ ->
            ExplicitGcsFileIO().apply { initialize(localFileIoProperties) }
        }

    private class ExplicitGcsFileIO : GCSFileIO() {
        override fun setCredentials(credentials: List<StorageCredential>) = Unit
    }

    companion object {
        private val fileIoKeys =
            setOf(
                GCPProperties.GCS_PROJECT_ID,
                GCPProperties.GCS_OAUTH2_TOKEN,
                GCPProperties.GCS_SERVICE_HOST,
                GCPProperties.GCS_NO_AUTH,
            )

        internal fun pinnedFileIoProperties(props: Map<String, String>): Map<String, String> {
            if (props[GCPProperties.GCS_OAUTH2_TOKEN].isNullOrBlank()) {
                throw ConfigErrorException(
                    "GCS Data Lake could not get an access token from the service account key. Check that service_account_json is a valid service account key.",
                )
            }
            return props.filterKeys { it in fileIoKeys }
        }
    }
}
