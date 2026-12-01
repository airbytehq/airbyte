/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.fusion

import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.UUID
import org.slf4j.LoggerFactory

class FusionConfiguration(
    val bucket: String,
    val tokenFile: Path,
    val endpoint: String? = null,
    val connectionId: UUID,
    val workspaceId: UUID,
    val sourceId: UUID,
    val prefix: String,
    val organizationId: UUID,
    val destinationId: UUID,
) {
    internal val objectPrefix: String
        get() =
            "$prefix/organizations/$organizationId/workspaces/$workspaceId/sources/$sourceId/connections/$connectionId/destinations/$destinationId/syncs/"

    companion object {
        private val log = LoggerFactory.getLogger(FusionConfiguration::class.java)

        @JvmStatic
        fun fromEnvironment(env: Map<String, String>): FusionConfiguration? {
            if (!env["AIRBYTE_FUSION_GCS_ENABLED"].equals("true", ignoreCase = true)) return null
            fun required(name: String): String =
                env[name]?.takeIf { it.isNotBlank() }
                    ?: error("$name is required when AIRBYTE_FUSION_GCS_ENABLED=true")
            fun id(name: String): UUID {
                val envName = "AIRBYTE_${name}_ID"
                val value = required(envName)
                val parsed = runCatching { UUID.fromString(value) }.getOrNull()
                require(parsed != null && parsed.toString().equals(value, ignoreCase = true)) {
                    "$envName must be a canonical UUID"
                }
                return parsed
            }
            val pathVariable = "AIRBYTE_FUSION_GCS_TOKEN_FILE"
            val tokenFileValue = required(pathVariable)
            val tokenFile =
                try {
                    Path.of(tokenFileValue)
                } catch (_: InvalidPathException) {
                    throw IllegalArgumentException("$pathVariable must be an absolute path")
                }
            require(tokenFile.isAbsolute) { "$pathVariable must be an absolute path" }
            val connectionId = id("CONNECTION")
            val workspaceId = id("WORKSPACE")
            val sourceId = id("SOURCE")
            val organizationId = id("ORGANIZATION")
            val destinationId = id("DESTINATION")
            val token = FusionGcsCredentials.readAtStartup(tokenFile)
            if (token is FusionGcsCredentials.Disabled) {
                log.info("Fusion copy disabled by Platform: {}", token.reason)
                return null
            }
            token as FusionGcsCredentials.Token
            return FusionConfiguration(
                    bucket = token.bucket,
                    tokenFile = tokenFile,
                    endpoint = env["AIRBYTE_FUSION_GCS_ENDPOINT"],
                    connectionId = connectionId,
                    workspaceId = workspaceId,
                    sourceId = sourceId,
                    prefix = token.objectPrefix.substringBefore("/organizations/"),
                    organizationId = organizationId,
                    destinationId = destinationId,
                )
                .also {
                    require(token.objectPrefix == it.objectPrefix) {
                        "Fusion token scope ${token.objectPrefix} does not cover ${it.objectPrefix}"
                    }
                }
        }
    }
}
