/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.ConnectorSpecification
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

/**
 * The `spec` output depends on the deployment ([MsSqlServerSourceSpecificationExtender]): on
 * Airbyte Cloud (`AIRBYTE_EDITION=CLOUD`) the Encryption option defaults to
 * `encrypted_trust_server_certificate` and that option comes first; everywhere else the generated
 * spec is returned as is, with no `default` and `Unencrypted` first.
 */
class MsSqlServerSourceSpecTest {

    @Test
    fun testCloudDefaultsToEncryptedTrustServerCertificate() {
        val sslMode: JsonNode = sslMode(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
        Assertions.assertEquals(
            MsSqlServerSourceSpecificationExtender.CLOUD_DEFAULT_SSL_MODE,
            sslMode["default"]?.asText(),
            sslMode.toString(),
        )
        Assertions.assertEquals(
            listOf(
                "encrypted_trust_server_certificate",
                "unencrypted",
                "encrypted_verify_certificate",
            ),
            modes(sslMode),
        )
    }

    @Test
    fun testSelfManagedHasNoDefaultAndKeepsUnencryptedFirst() {
        val sslMode: JsonNode = sslMode()
        Assertions.assertNull(sslMode["default"], sslMode.toString())
        Assertions.assertEquals(
            listOf(
                "unencrypted",
                "encrypted_trust_server_certificate",
                "encrypted_verify_certificate",
            ),
            modes(sslMode),
        )
    }

    /** Nothing but the Encryption default and option order differs between the editions. */
    @Test
    fun testOnlyTheEncryptionDefaultDiffersBetweenEditions() {
        val cloud: ObjectNode =
            spec(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT).connectionSpecification as ObjectNode
        val selfManaged: ObjectNode = spec().connectionSpecification as ObjectNode
        Assertions.assertEquals(
            modes(selfManaged["properties"]["ssl_mode"]).toSet(),
            modes(cloud["properties"]["ssl_mode"]).toSet(),
        )
        for (schema in listOf(cloud, selfManaged)) {
            (schema["properties"] as ObjectNode).remove("ssl_mode")
        }
        Assertions.assertEquals(selfManaged, cloud)
    }

    @Test
    fun testReplicationMethods() {
        for (featureFlags in listOf(emptyArray(), arrayOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))) {
            val options: JsonNode =
                spec(*featureFlags).connectionSpecification["properties"]["replication_method"][
                    "oneOf"]
            Assertions.assertEquals(
                listOf("STANDARD", "CDC", "CHANGE_TRACKING"),
                options.map { it["properties"]["method"]["enum"].single().asText() },
            )
            Assertions.assertEquals(Jsons.readTree(CHANGE_TRACKING_OPTION), options.last())
        }
    }

    private fun spec(vararg featureFlags: FeatureFlag): ConnectorSpecification =
        CliRunner.source("spec", null, null, null, *featureFlags).run().specs().last()

    private fun sslMode(vararg featureFlags: FeatureFlag): JsonNode =
        spec(*featureFlags).connectionSpecification["properties"]["ssl_mode"]

    private fun modes(sslMode: JsonNode): List<String?> =
        sslMode["oneOf"].map { MsSqlServerSourceSpecificationExtender.modeOf(it) }

    companion object {
        const val CHANGE_TRACKING_OPTION =
            """
{
  "title": "Read Changes using Change Tracking",
  "description": "Incrementally reads new inserts, updates, and deletes using SQL Server's <a href=\"https://docs.airbyte.com/integrations/sources/mssql/#change-tracking\">Change Tracking feature</a>. This must be enabled on your database and on each table to read this way. Tables without it can use a cursor column.",
  "type": "object",
  "additionalProperties": true,
  "properties": {
    "method": {
      "type": "string",
      "enum": ["CHANGE_TRACKING"],
      "default": "CHANGE_TRACKING"
    },
    "invalid_change_version_behavior": {
      "title": "Invalid Change Version Behavior (Advanced)",
      "description": "Determines whether Airbyte should fail or re-sync a table when SQL Server no longer has all of its changes since the last sync, for example because they are older than the retention period. If 'Fail sync' is chosen, a user will have to manually refresh the stream and remove its existing records before being able to continue syncing data. If 'Re-sync data' is chosen, Airbyte will automatically read the table again, which could lead to higher cloud costs, and rows deleted in the meantime will remain in the destination.",
      "type": "string",
      "enum": ["Fail sync", "Re-sync data"],
      "default": "Fail sync",
      "order": 1,
      "always_show": true
    }
  },
  "required": ["method"]
}
"""
    }
}
