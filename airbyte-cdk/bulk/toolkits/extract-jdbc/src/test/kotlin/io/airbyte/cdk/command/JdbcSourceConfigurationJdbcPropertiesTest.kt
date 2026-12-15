/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshConnectionOptions
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import java.time.Duration
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JdbcSourceConfigurationJdbcPropertiesTest {

    private class Config(
        override val connectorJdbcProperties: Map<String, String>,
        override val jdbcUrlParams: String?,
        override val allowedJdbcUrlParams: Set<String>,
        override val featureFlags: Set<FeatureFlag>,
        override val jdbcUrlParamsEnforcement: JdbcUrlParams.Enforcement =
            JdbcUrlParams.Enforcement.FAIL,
    ) : JdbcSourceConfiguration {
        override val jdbcUrlFmt: String = "jdbc:test://%s:%d"
        override val namespaces: Set<String> = setOf("PUBLIC")
        override val tableFilters: List<TableFilter> = emptyList()
        override val realHost: String = "localhost"
        override val realPort: Int = 1
        override val sshTunnel: SshTunnelMethodConfiguration = SshNoTunnelMethod
        override val sshConnectionOptions: SshConnectionOptions =
            SshConnectionOptions.fromAdditionalProperties(emptyMap())
        override val global: Boolean = false
        override val maxSnapshotReadDuration: Duration? = null
        override val checkpointTargetInterval: Duration = Duration.ofMinutes(1)
        override val maxConcurrency: Int = 1
        override val resourceAcquisitionHeartbeat: Duration = Duration.ofMillis(10)
    }

    private val cloud = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)

    @Test
    fun noUrlParamsReturnsConnectorProperties() {
        val config = Config(mapOf("user" to "u"), null, emptySet(), cloud)
        Assertions.assertEquals(mapOf("user" to "u"), config.jdbcProperties)
    }

    @Test
    fun urlParamsAreMergedAndReplaceConnectorProperties() {
        val config =
            Config(
                mapOf("user" to "u", "loginTimeout" to "10"),
                "loginTimeout=30&socketTimeout=60",
                setOf("loginTimeout", "socketTimeout"),
                cloud,
            )
        Assertions.assertEquals(
            mapOf("user" to "u", "loginTimeout" to "30", "socketTimeout" to "60"),
            config.jdbcProperties,
        )
    }

    @Test
    fun unlistedNameIsPassedOnCloudWithWarn() {
        val config =
            Config(
                mapOf("user" to "u"),
                "socketTimeout=60",
                setOf("loginTimeout"),
                cloud,
                JdbcUrlParams.Enforcement.WARN,
            )
        Assertions.assertEquals(
            mapOf("user" to "u", "socketTimeout" to "60"),
            config.jdbcProperties,
        )
    }

    @Test
    fun unlistedNameFailsOnCloud() {
        val config = Config(mapOf("user" to "u"), "socketTimeout=60", emptySet(), cloud)
        assertThrows<ConfigErrorException> { config.jdbcProperties }
    }

    @Test
    fun unlistedNameIsAcceptedOffCloud() {
        val config = Config(mapOf("user" to "u"), "socketTimeout=60", emptySet(), emptySet())
        Assertions.assertEquals(
            mapOf("user" to "u", "socketTimeout" to "60"),
            config.jdbcProperties,
        )
    }
}
