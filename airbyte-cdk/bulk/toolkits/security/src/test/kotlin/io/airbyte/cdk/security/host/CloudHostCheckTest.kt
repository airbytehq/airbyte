/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.host

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class CloudHostCheckTest {

    private val cloud: Set<FeatureFlag> = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    private val notCloud: Set<FeatureFlag> = emptySet()

    @Test
    fun testMessages() {
        Assertions.assertEquals(
            "Airbyte Cloud cannot reach a database on your own machine. " +
                "Use a hostname reachable from the internet, or configure an SSH tunnel.",
            CloudHostCheck.LOCAL_HOST_MESSAGE,
        )
        Assertions.assertEquals(
            "Enter only the hostname in Host; put the port in the Port field.",
            CloudHostCheck.HOST_SYNTAX_MESSAGE,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "localhost",
                "LOCALHOST",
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
                "::ffff:127.0.0.1",
            ],
    )
    fun testLocalHostWithoutTunnelOnCloudIsRejected(host: String) {
        assertRejected(CloudHostCheck.LOCAL_HOST_MESSAGE, host, tunnelled = false, cloud)
    }

    @ParameterizedTest
    @ValueSource(strings = ["localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]"])
    fun testLocalHostWithTunnelOnCloudIsAccepted(host: String) {
        assertAccepted(host, tunnelled = true, cloud)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "postgres://user@host:5432/db",
                "jdbc:mysql://host:3306/db",
                "https://host",
                "https://host/",
                "host/db",
                "/host",
                "user@host",
                "user:password@host",
                "host:5432",
                "host:",
                " host:5432 ",
                "localhost:5432",
                "127.0.0.1:5432",
                "[::1]:5432",
                "[2001:db8::1]:5432",
                "[2001:db8::1]:",
            ],
    )
    fun testHostWithExtraSyntaxOnCloudIsRejected(host: String) {
        // The syntax message does not depend on the tunnel: the field content is wrong either way.
        assertRejected(CloudHostCheck.HOST_SYNTAX_MESSAGE, host, tunnelled = false, cloud)
        assertRejected(CloudHostCheck.HOST_SYNTAX_MESSAGE, host, tunnelled = true, cloud)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "db.example.com",
                " db.example.com ",
                "my-host",
                "10.0.0.5",
                "192.168.1.1",
                "128.0.0.1",
                "2001:db8::1",
                "[2001:db8::1]",
                "fe80::1",
                "0:0:0:0:0:0:0:2",
                "::ffff:10.0.0.5",
                "xyz:abc:def",
                "",
            ],
    )
    fun testReachableHostOnCloudIsAccepted(host: String) {
        assertAccepted(host, tunnelled = false, cloud)
        assertAccepted(host, tunnelled = true, cloud)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "localhost",
                "127.0.0.1",
                "0.0.0.0",
                "::1",
                "[::1]",
                "postgres://user@host:5432/db",
                "user@host",
                "host/db",
                "host:5432",
                "localhost:5432",
                "[::1]:5432",
            ],
    )
    fun testEverythingIsAcceptedOutsideCloud(host: String) {
        assertAccepted(host, tunnelled = false, notCloud)
        assertAccepted(host, tunnelled = true, notCloud)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "https://acct.snowflakecomputing.com",
                "https://acct.snowflakecomputing.com/",
                "jdbc:snowflake://acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com/console",
                "user@acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com:443",
                " https://acct.snowflakecomputing.com ",
                "postgres://user@localhost:5432/db",
            ],
    )
    fun testSyntaxOnlyCheckRejectsExtraSyntaxOnCloud(host: String) {
        assertSyntaxRejected(CloudHostCheck.HOST_SYNTAX_MESSAGE, host, cloud, message = null)
        assertSyntaxRejected(CUSTOM_MESSAGE, host, cloud, message = CUSTOM_MESSAGE)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "acct.snowflakecomputing.com",
                " acct.snowflakecomputing.com ",
                "db.example.com",
                "10.0.0.5",
                "[2001:db8::1]",
                "",
                // No loopback check in the syntax-only variant.
                "localhost",
                "127.0.0.1",
                "0.0.0.0",
                "::1",
                "[::1]",
            ],
    )
    fun testSyntaxOnlyCheckAcceptsPlainHostOnCloud(host: String) {
        CloudHostCheck.validateHostSyntax(host, cloud)
        CloudHostCheck.validateHostSyntax(host, cloud, CUSTOM_MESSAGE)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "https://acct.snowflakecomputing.com",
                "user@acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com/console",
                "acct.snowflakecomputing.com:443",
                "localhost",
            ],
    )
    fun testSyntaxOnlyCheckAcceptsEverythingOutsideCloud(host: String) {
        CloudHostCheck.validateHostSyntax(host, notCloud)
        CloudHostCheck.validateHostSyntax(host, notCloud, CUSTOM_MESSAGE)
    }

    @Test
    fun testSyntaxMessageWinsOverLocalHostMessage() {
        // A loopback host with extra syntax: the user must first fix what is in the field.
        assertRejected(
            CloudHostCheck.HOST_SYNTAX_MESSAGE,
            "postgres://user@localhost:5432/db",
            tunnelled = false,
            cloud,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "host:5432",
                "host:",
                "[2001:db8::1]:5432",
                "[2001:db8::1]:",
                "https://host",
                "host/db",
                "user@host",
            ],
    )
    fun testHasExtraSyntax(host: String) {
        Assertions.assertTrue(CloudHostCheck.hasExtraSyntax(host), host)
    }

    @ParameterizedTest
    @ValueSource(strings = ["host", "db.example.com", "10.0.0.5", "2001:db8::1", "[::1]", "::", ""])
    fun testHasNoExtraSyntax(host: String) {
        Assertions.assertFalse(CloudHostCheck.hasExtraSyntax(host), host)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "localhost",
                "LocalHost",
                "127.0.0.1",
                "127.9.9.9",
                "0.0.0.0",
                "::1",
                "[::1]",
                "::",
                "[::]",
                "0:0:0:0:0:0:0:0",
                "::ffff:127.0.0.1",
            ],
    )
    fun testIsLoopbackOrUnspecified(host: String) {
        Assertions.assertTrue(CloudHostCheck.isLoopbackOrUnspecified(host), host)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "db.example.com",
                "localhost.example.com",
                "128.0.0.1",
                "10.0.0.5",
                "0.0.0.1",
                "2001:db8::1",
                "[2001:db8::1]",
                "::2",
                // Text that is not an address.
                "999.0.0.1",
                "xyz:abc:def",
                "1:2:3:4:5:6:7:8:9",
                "",
            ],
    )
    fun testIsNotLoopbackOrUnspecified(host: String) {
        Assertions.assertFalse(CloudHostCheck.isLoopbackOrUnspecified(host), host)
    }

    private fun assertRejected(
        expectedMessage: String,
        host: String,
        tunnelled: Boolean,
        featureFlags: Set<FeatureFlag>,
    ) {
        val e: ConfigErrorException =
            assertThrows<ConfigErrorException>("host '$host'") {
                CloudHostCheck.validate(host, tunnelled, featureFlags)
            }
        Assertions.assertEquals(expectedMessage, e.message, "host '$host'")
        Assertions.assertNull(e.cause, "host '$host'")
    }

    private fun assertAccepted(
        host: String,
        tunnelled: Boolean,
        featureFlags: Set<FeatureFlag>,
    ) {
        // Any exception fails the test; the parameterized test name already carries the host.
        CloudHostCheck.validate(host, tunnelled, featureFlags)
    }

    /** [message] null exercises the default argument of [CloudHostCheck.validateHostSyntax]. */
    private fun assertSyntaxRejected(
        expectedMessage: String,
        host: String,
        featureFlags: Set<FeatureFlag>,
        message: String?,
    ) {
        val e: ConfigErrorException =
            assertThrows<ConfigErrorException>("host '$host'") {
                if (message == null) {
                    CloudHostCheck.validateHostSyntax(host, featureFlags)
                } else {
                    CloudHostCheck.validateHostSyntax(host, featureFlags, message)
                }
            }
        Assertions.assertEquals(expectedMessage, e.message, "host '$host'")
    }

    companion object {
        private const val CUSTOM_MESSAGE: String = "Enter only the host domain in Host."
    }
}
