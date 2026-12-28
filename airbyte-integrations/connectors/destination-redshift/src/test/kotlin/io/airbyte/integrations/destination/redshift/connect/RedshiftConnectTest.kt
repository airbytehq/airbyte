/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.connect

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import io.airbyte.integrations.destination.redshift.config.RedshiftConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RedshiftConnectTest {

    @Test
    fun `Cloud rejects authentication properties even when blank`() {
        val flags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
        for (params in listOf("IAMAuth=true", " Plugin_Name = ", "ssl=true&Profile=default")) {
            val configuration = config(jdbcUrlParams = params)
            assertThrows<ConfigErrorException> {
                RedshiftConnect(configuration, flags).buildConnectionProperties()
            }
        }
        assertEquals(
            "60",
            RedshiftConnect(config(jdbcUrlParams = "connectTimeout=60"), flags)
                .buildConnectionProperties()["connectTimeout"],
        )
    }

    @Test
    fun `Cloud requires host and database without embedded JDBC options`() {
        val flags = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
        for (delimiter in listOf(';', '?')) {
            assertThrows<ConfigErrorException>("host delimiter: $delimiter") {
                RedshiftConnect(config(host = "host$delimiter"), flags).createDataSource()
            }
            assertThrows<ConfigErrorException>("database delimiter: $delimiter") {
                RedshiftConnect(config(database = "database$delimiter"), flags).createDataSource()
            }
        }
    }

    @Test
    fun `self managed preserves authentication properties`() {
        val connect = RedshiftConnect(config(jdbcUrlParams = "Profile=default"), emptySet())
        assertEquals("default", connect.buildConnectionProperties()["Profile"])
    }

    private fun config(
        host: String = "my-cluster.redshift.amazonaws.com",
        port: Int = 5439,
        database: String = "mydb",
        schema: String = "public",
        username: String = "admin",
        password: String = "secret",
        jdbcUrlParams: String? = null,
        tunnelMethod: SshTunnelMethodConfiguration? = null,
    ) =
        RedshiftConfiguration(
            host = host,
            port = port,
            database = database,
            schema = schema,
            username = username,
            password = password,
            jdbcUrlParams = jdbcUrlParams,
            uploadingMethod = null,
            tunnelMethod = tunnelMethod,
            dropCascade = false,
        )

    @Test
    fun `resolveEndpoint returns host and port when tunnel is null`() {
        val connect = RedshiftConnect(config(), emptySet())

        assertEquals("my-cluster.redshift.amazonaws.com:5439", connect.resolveEndpoint())
    }

    @Test
    fun `resolveEndpoint returns host and port with SshNoTunnelMethod`() {
        val connect = RedshiftConnect(config(tunnelMethod = SshNoTunnelMethod), emptySet())

        assertEquals("my-cluster.redshift.amazonaws.com:5439", connect.resolveEndpoint())
    }

    @Test
    fun `createDataSource builds clean JDBC URL even with jdbcUrlParams`() {
        val connect = RedshiftConnect(config(jdbcUrlParams = "ssl=true&timeout=30"), emptySet())

        connect.createDataSource().use { ds ->
            // jdbc_url_params are set as data source properties, not appended to the URL
            assertEquals(
                "jdbc:redshift://my-cluster.redshift.amazonaws.com:5439/mydb",
                ds.jdbcUrl,
            )
        }
    }

    @Test
    fun `createDataSource sets credentials and schema`() {
        val connect =
            RedshiftConnect(
                config(username = "etl_user", password = "p@ss", schema = "raw_data"),
                emptySet(),
            )

        connect.createDataSource().use { ds ->
            assertEquals("etl_user", ds.username)
            assertEquals("p@ss", ds.password)
            assertEquals("raw_data", ds.schema)
        }
    }

    @Test
    fun `createDataSource sets HikariCP pool configuration`() {
        val connect = RedshiftConnect(config(), emptySet())

        connect.createDataSource().use { ds ->
            assertEquals(120_000L, ds.connectionTimeout) // 2 minutes
            assertEquals(0, ds.minimumIdle)
            assertEquals(-1L, ds.initializationFailTimeout)
        }
    }

    // --- buildConnectionProperties tests ---

    @Test
    fun `buildConnectionProperties returns default SSL properties when no user params`() {
        val connect = RedshiftConnect(config(), emptySet())
        val props = connect.buildConnectionProperties()

        assertEquals("true", props["ssl"])
        assertEquals(RedshiftConnect.SSL_FACTORY, props["sslfactory"])
        assertEquals(2, props.size)
    }

    @Test
    fun `buildConnectionProperties drops sslfactory when user provides sslmode`() {
        val connect =
            RedshiftConnect(config(jdbcUrlParams = "ssl=true&sslmode=require"), emptySet())
        val props = connect.buildConnectionProperties()

        assertEquals("true", props["ssl"])
        assertEquals("require", props["sslmode"])
        assertFalse(
            props.containsKey("sslfactory"),
            "sslfactory must be absent when sslmode is set",
        )
        assertEquals(2, props.size)
    }

    @Test
    fun `buildConnectionProperties allows user to override sslfactory`() {
        val connect =
            RedshiftConnect(
                config(jdbcUrlParams = "sslfactory=com.example.CustomFactory"),
                emptySet(),
            )
        val props = connect.buildConnectionProperties()

        assertEquals("true", props["ssl"])
        assertEquals("com.example.CustomFactory", props["sslfactory"])
        assertEquals(2, props.size)
    }

    @Test
    fun `buildConnectionProperties preserves non-SSL user params alongside defaults`() {
        val connect =
            RedshiftConnect(
                config(jdbcUrlParams = "connectTimeout=60&tcpKeepAlive=true"),
                emptySet(),
            )
        val props = connect.buildConnectionProperties()

        assertEquals("true", props["ssl"])
        assertEquals(RedshiftConnect.SSL_FACTORY, props["sslfactory"])
        assertEquals("60", props["connectTimeout"])
        assertEquals("true", props["tcpKeepAlive"])
        assertEquals(4, props.size)
    }

    // --- allow list tests ---

    @Test
    fun `Cloud keeps listed params and ignores others`() {
        val props =
            RedshiftConnect(
                    config(
                        jdbcUrlParams =
                            "socketTimeout=60&queryGroup=etl&sslfactory=com.example.F&logpath=x&options=y",
                    ),
                    setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
                .buildConnectionProperties()

        assertEquals(
            mapOf(
                "ssl" to "true",
                "sslfactory" to RedshiftConnect.SSL_FACTORY,
                "socketTimeout" to "60",
                "queryGroup" to "etl",
            ),
            props,
        )
    }

    @Test
    fun `Cloud keeps sslmode and drops the non-validating factory`() {
        val props =
            RedshiftConnect(
                    config(jdbcUrlParams = "sslmode=verify-full&sslfactory=com.example.F"),
                    setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
                .buildConnectionProperties()

        assertEquals(mapOf("ssl" to "true", "sslmode" to "verify-full"), props)
    }

    @Test
    fun `user params replace defaults in any capitalization`() {
        val props =
            RedshiftConnect(
                    config(jdbcUrlParams = "SSLFactory=com.example.CustomFactory"),
                    emptySet(),
                )
                .buildConnectionProperties()

        assertEquals(
            mapOf("ssl" to "true", "SSLFactory" to "com.example.CustomFactory"),
            props,
        )
    }

    @Test
    fun `values are URL-decoded`() {
        val props =
            RedshiftConnect(config(jdbcUrlParams = "ApplicationName=a%20b"), emptySet())
                .buildConnectionProperties()

        assertEquals("a b", props["ApplicationName"])
    }

    @Test
    fun `Cloud ignores a param outside the list even when its value is not valid URL encoding`() {
        val props =
            RedshiftConnect(
                    config(jdbcUrlParams = "logpath=100%&socketTimeout=60"),
                    setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
                )
                .buildConnectionProperties()

        assertFalse(props.containsKey("logpath"))
        assertEquals("60", props["socketTimeout"])
    }

    @Test
    fun `malformed params are refused`() {
        assertThrows<ConfigErrorException> {
            RedshiftConnect(config(jdbcUrlParams = "socketTimeout=60&tcpKeepAlive"), emptySet())
                .buildConnectionProperties()
        }
    }
}
