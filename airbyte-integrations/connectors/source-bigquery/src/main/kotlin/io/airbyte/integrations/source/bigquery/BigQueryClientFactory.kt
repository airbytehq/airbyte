/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.bigquery

import com.google.api.gax.rpc.FixedHeaderProvider
import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.cloud.NoCredentials
import com.google.cloud.bigquery.BigQuery
import com.google.cloud.bigquery.BigQueryOptions
import io.airbyte.cdk.ConfigErrorException
import java.io.IOException
import java.net.URI

/**
 * Builds the native [BigQuery] client used for schema discovery, from the same credentials as the
 * JDBC connection. The JDBC driver's `DatabaseMetaData` flattens STRUCT and ARRAY columns to a
 * single `STRUCT`/`ARRAY` type name; the native `tables.get` response carries the nested fields and
 * the primary key constraints.
 *
 * The client's default project is the job project (any job the client runs is billed there); the
 * metadata calls always name the data project explicitly.
 */
object BigQueryClientFactory {
    const val USER_AGENT = "airbyte/source-bigquery (GPN: Airbyte)"

    fun create(config: BigQuerySourceConfiguration): BigQuery {
        val builder: BigQueryOptions.Builder =
            BigQueryOptions.newBuilder()
                .setProjectId(config.jobProjectId)
                .setHeaderProvider(FixedHeaderProvider.create("user-agent", USER_AGENT))
        if (config.emulatorHost != null) {
            builder.setHost(config.emulatorHost).setCredentials(NoCredentials.getInstance())
        } else {
            val credentials: ServiceAccountCredentials =
                try {
                    ServiceAccountCredentials.fromStream(config.credentialsJson.byteInputStream())
                        .toBuilder()
                        .setTokenServerUri(
                            URI.create(BigQuerySourceConfigurationFactory.GOOGLE_TOKEN_ENDPOINT),
                        )
                        .setUniverseDomain("googleapis.com")
                        .build()
                } catch (_: IOException) {
                    throw ConfigErrorException(
                        "Unable to parse 'credentials_json' as a service account key.",
                    )
                }
            builder.setCredentials(credentials)
        }
        return builder.build().service
    }
}
