/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.host

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.check.CloudHostCheck as ExtractJdbcCloudHostCheck
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.security.policy.isTunnel
import io.airbyte.cdk.ssh.SshKeyAuthTunnelMethod
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Runs one table of cases against [CloudHostCheck] of this toolkit and against
 * `io.airbyte.cdk.check.CloudHostCheck` of the extract-jdbc toolkit, and asserts the same outcome
 * and the same message from both.
 *
 * This test, and the test dependency on extract-jdbc that exists for it, are removed together with
 * the extract-jdbc object.
 */
class CloudHostCheckEquivalenceTest {

    /** What a call did: it returned, or it threw [exception] with [message]. */
    private data class Outcome(val exception: String?, val message: String?)

    private val tunnelMethods: Map<String, SshTunnelMethodConfiguration?> =
        linkedMapOf(
            "no tunnel setting" to null,
            "no tunnel" to SshNoTunnelMethod,
            "key tunnel" to
                SshKeyAuthTunnelMethod(
                    host = "bastion.example.com",
                    port = 22,
                    user = "airbyte",
                    key = "not a key",
                ),
            "password tunnel" to
                SshPasswordAuthTunnelMethod(
                    host = "bastion.example.com",
                    port = 22,
                    user = "airbyte",
                    password = "not a password",
                ),
        )

    private val deployments: Map<String, Set<FeatureFlag>> =
        linkedMapOf(
            "cloud" to setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT),
            "not cloud" to emptySet(),
        )

    @Test
    fun messagesAreTheSame() {
        assertEquals(
            ExtractJdbcCloudHostCheck.LOCAL_HOST_MESSAGE,
            CloudHostCheck.LOCAL_HOST_MESSAGE,
        )
        assertEquals(
            ExtractJdbcCloudHostCheck.HOST_SYNTAX_MESSAGE,
            CloudHostCheck.HOST_SYNTAX_MESSAGE,
        )
    }

    /** One test for each host: every tunnel method in both deployments. */
    @TestFactory
    fun validateDoesTheSame(): List<DynamicTest> = HOSTS.map { host ->
        dynamicTest("'$host'") {
            for ((tunnelName, tunnelMethod) in tunnelMethods) {
                for ((deploymentName, featureFlags) in deployments) {
                    val expected: Outcome = outcomeOf {
                        ExtractJdbcCloudHostCheck.validate(host, tunnelMethod, featureFlags)
                    }
                    val actual: Outcome = outcomeOf {
                        CloudHostCheck.validate(host, tunnelMethod.isTunnel(), featureFlags)
                    }
                    assertEquals(expected, actual, "$tunnelName, $deploymentName")
                }
            }
        }
    }

    /** One test for each host: the default and a custom message in both deployments. */
    @TestFactory
    fun validateHostSyntaxDoesTheSame(): List<DynamicTest> = HOSTS.map { host ->
        dynamicTest("'$host'") {
            for ((deploymentName, featureFlags) in deployments) {
                assertEquals(
                    outcomeOf { ExtractJdbcCloudHostCheck.validateHostSyntax(host, featureFlags) },
                    outcomeOf { CloudHostCheck.validateHostSyntax(host, featureFlags) },
                    "default message, $deploymentName",
                )
                assertEquals(
                    outcomeOf {
                        ExtractJdbcCloudHostCheck.validateHostSyntax(
                            host,
                            featureFlags,
                            CUSTOM_MESSAGE,
                        )
                    },
                    outcomeOf {
                        CloudHostCheck.validateHostSyntax(host, featureFlags, CUSTOM_MESSAGE)
                    },
                    "custom message, $deploymentName",
                )
            }
        }
    }

    /** The table reaches each of the three outcomes, so the comparison covers them all. */
    @Test
    fun tableReachesEveryOutcome() {
        val cloud: Set<FeatureFlag> = deployments.getValue("cloud")
        val outcomes: Set<Outcome> =
            HOSTS.flatMap { host ->
                    listOf(true, false).map { tunnelled ->
                        outcomeOf { CloudHostCheck.validate(host, tunnelled, cloud) }
                    }
                }
                .toSet()
        val configError: String = ConfigErrorException::class.java.name
        assertEquals(
            setOf(
                Outcome(null, null),
                Outcome(configError, CloudHostCheck.LOCAL_HOST_MESSAGE),
                Outcome(configError, CloudHostCheck.HOST_SYNTAX_MESSAGE),
            ),
            outcomes,
        )
        val custom: Set<Outcome> =
            HOSTS.map { host ->
                    outcomeOf { CloudHostCheck.validateHostSyntax(host, cloud, CUSTOM_MESSAGE) }
                }
                .toSet()
        assertEquals(setOf(Outcome(null, null), Outcome(configError, CUSTOM_MESSAGE)), custom)
    }

    private fun outcomeOf(call: () -> Unit): Outcome =
        try {
            call()
            Outcome(null, null)
        } catch (e: Exception) {
            Outcome(e.javaClass.name, e.message)
        }

    private companion object {
        const val CUSTOM_MESSAGE: String = "Enter only the host domain in Host."

        val HOSTS: List<String> =
            listOf(
                // Loopback and unspecified addresses.
                "localhost",
                "LOCALHOST",
                "LocalHost",
                "  localhost  ",
                "127.0.0.1",
                "127.1.2.3",
                "127.255.255.255",
                "0.0.0.0",
                "::1",
                "[::1]",
                "0:0:0:0:0:0:0:1",
                "::",
                "[::]",
                "0:0:0:0:0:0:0:0",
                "::ffff:127.0.0.1",
                // More than a host name.
                "postgres://user@host:5432/db",
                "postgres://user@localhost:5432/db",
                "jdbc:mysql://host:3306/db",
                "jdbc:snowflake://acct.snowflakecomputing.com",
                "https://host",
                "https://host/",
                "https://acct.snowflakecomputing.com",
                " https://acct.snowflakecomputing.com ",
                "host/db",
                "/host",
                "acct.snowflakecomputing.com/console",
                "user@host",
                "user:password@host",
                "user@acct.snowflakecomputing.com",
                "host:5432",
                "host:",
                " host:5432 ",
                "acct.snowflakecomputing.com:443",
                "localhost:5432",
                "127.0.0.1:5432",
                "[::1]:5432",
                "[2001:db8::1]:5432",
                "[2001:db8::1]:",
                // Host names and addresses that pass.
                "db.example.com",
                " db.example.com ",
                "acct.snowflakecomputing.com",
                "my-host",
                "localhost.example.com",
                "10.0.0.5",
                "192.168.1.1",
                "128.0.0.1",
                "0.0.0.1",
                "2001:db8::1",
                "[2001:db8::1]",
                "fe80::1",
                "0:0:0:0:0:0:0:2",
                "::ffff:10.0.0.5",
                // Text that is not an address.
                "999.0.0.1",
                "xyz:abc:def",
                "1:2:3:4:5:6:7:8:9",
                "[]",
                "",
                "   ",
            )
    }
}
