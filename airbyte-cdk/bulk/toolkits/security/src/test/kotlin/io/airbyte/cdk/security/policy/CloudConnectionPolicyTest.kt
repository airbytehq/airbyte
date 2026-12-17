/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.policy

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.security.policy.CloudConnectionPolicy.Enforcement
import io.airbyte.cdk.ssh.SshKeyAuthTunnelMethod
import io.airbyte.cdk.ssh.SshNoTunnelMethod
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class CloudConnectionPolicyTest {

    private val cloud: Set<FeatureFlag> = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    private val notCloud: Set<FeatureFlag> = emptySet()

    /** What one call of `enforce` did. */
    private data class Observed(val thrown: ConfigErrorException?, val logs: List<CapturedLog>) {
        val result: String
            get() =
                when {
                    thrown != null && logs.isEmpty() -> "REFUSED"
                    thrown == null && logs.size == 1 -> "WARNED"
                    thrown == null && logs.isEmpty() -> "SILENT"
                    else -> "refused=${thrown != null}, logs=$logs"
                }
    }

    private fun observe(call: () -> Unit): Observed =
        LogCapture().use { capture ->
            val thrown: ConfigErrorException? =
                try {
                    call()
                    null
                } catch (e: ConfigErrorException) {
                    e
                }
            Observed(thrown, capture.events.filter { it.logger == LOGGER })
        }

    // --- The messages, as text -----------------------------------------------------------------

    @Test
    fun messagesAreFixed() {
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption or an SSH tunnel.",
            CloudConnectionPolicy.MESSAGE,
        )
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption.",
            CloudConnectionPolicy.MESSAGE_NO_TUNNEL,
        )
        assertEquals(
            "Cloud connection policy not satisfied:",
            CloudConnectionPolicy.WARNING_PREFIX,
        )
    }

    @Test
    fun refusalWithATunnelSettingHasTheMessage() {
        val observed = observe {
            CloudConnectionPolicy.enforce(ConnectionSecurity(false, false), cloud)
        }
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption or an SSH tunnel.",
            observed.thrown?.message,
        )
        assertNull(observed.thrown?.cause)
        assertEquals("REFUSED", observed.result)
    }

    @Test
    fun refusalWithoutATunnelSettingHasTheOtherMessage() {
        val security =
            ConnectionSecurity(encrypted = false, tunnelled = false, tunnelAvailable = false)
        val observed = observe { CloudConnectionPolicy.enforce(security, cloud) }
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption.",
            observed.thrown?.message,
        )
    }

    @Test
    fun refusalListsTheEncryptingModes() {
        val withTunnel =
            ConnectionSecurity(
                encrypted = false,
                tunnelled = false,
                encryptedModes = listOf("require", "verify-ca", "verify-full"),
            )
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption or an SSH tunnel. " +
                "Select one of these modes: require, verify-ca, verify-full.",
            observe { CloudConnectionPolicy.enforce(withTunnel, cloud) }.thrown?.message,
        )

        val withoutTunnel =
            ConnectionSecurity(
                encrypted = false,
                tunnelled = false,
                tunnelAvailable = false,
                encryptedModes = listOf("encrypted_verify_certificate"),
            )
        assertEquals(
            "Connection from Airbyte Cloud requires SSL encryption. " +
                "Select one of these modes: encrypted_verify_certificate.",
            observe { CloudConnectionPolicy.enforce(withoutTunnel, cloud) }.thrown?.message,
        )
    }

    @Test
    fun refusalStartsWithTheMessageConstant() {
        // What a test of a connector can rely on, whatever the hint.
        for (tunnelAvailable in listOf(true, false)) {
            for (modes in listOf(emptyList(), listOf("a"), listOf("a", "b"))) {
                val security = ConnectionSecurity(false, false, tunnelAvailable, modes)
                val message: String =
                    observe { CloudConnectionPolicy.enforce(security, cloud) }.thrown!!.message!!
                val constant: String =
                    if (tunnelAvailable) CloudConnectionPolicy.MESSAGE
                    else CloudConnectionPolicy.MESSAGE_NO_TUNNEL
                assertTrue(message.startsWith(constant), message)
                assertEquals(modes.isEmpty(), message == constant, message)
            }
        }
    }

    // --- Truth table ---------------------------------------------------------------------------

    @ParameterizedTest(name = "encrypted={0} tunnelled={1} cloud={2} {3} -> {4}")
    @CsvSource(
        // encrypted, tunnelled, cloud, enforcement, result
        "false, false, true,  FAIL, REFUSED",
        "false, true,  true,  FAIL, SILENT",
        "true,  false, true,  FAIL, SILENT",
        "true,  true,  true,  FAIL, SILENT",
        "false, false, true,  WARN, WARNED",
        "false, true,  true,  WARN, SILENT",
        "true,  false, true,  WARN, SILENT",
        "true,  true,  true,  WARN, SILENT",
        "false, false, false, FAIL, SILENT",
        "false, true,  false, FAIL, SILENT",
        "true,  false, false, FAIL, SILENT",
        "true,  true,  false, FAIL, SILENT",
        "false, false, false, WARN, SILENT",
        "false, true,  false, WARN, SILENT",
        "true,  false, false, WARN, SILENT",
        "true,  true,  false, WARN, SILENT",
    )
    fun enforceFollowsTheTruthTable(
        encrypted: Boolean,
        tunnelled: Boolean,
        onCloud: Boolean,
        enforcement: Enforcement,
        expected: String,
    ) {
        val featureFlags: Set<FeatureFlag> = if (onCloud) cloud else notCloud
        // The message variant and the hint do not change the decision. A connector without a
        // tunnel setting cannot state a tunnel.
        for (tunnelAvailable in listOf(true, false).filter { it || !tunnelled }) {
            for (modes in listOf(emptyList(), listOf("require", "verify-full"))) {
                val security = ConnectionSecurity(encrypted, tunnelled, tunnelAvailable, modes)
                val observed = observe {
                    CloudConnectionPolicy.enforce(security, featureFlags, enforcement)
                }
                assertEquals(expected, observed.result, security.toString())
            }
        }
    }

    @ParameterizedTest(name = "encrypted={0} tunnelled={1} -> {2}")
    @CsvSource(
        "false, false, false",
        "false, true,  true",
        "true,  false, true",
        "true,  true,  true",
    )
    fun isSatisfiedWhenEncryptedOrTunnelled(
        encrypted: Boolean,
        tunnelled: Boolean,
        expected: Boolean,
    ) {
        for (tunnelAvailable in listOf(true, false).filter { it || !tunnelled }) {
            val security = ConnectionSecurity(encrypted, tunnelled, tunnelAvailable)
            assertEquals(expected, CloudConnectionPolicy.isSatisfied(security))
        }
    }

    @Test
    fun enforcementDefaultsToFail() {
        val security = ConnectionSecurity(encrypted = false, tunnelled = false)
        assertEquals("REFUSED", observe { CloudConnectionPolicy.enforce(security, cloud) }.result)
        assertEquals(listOf(Enforcement.FAIL, Enforcement.WARN), Enforcement.entries.toList())
    }

    @Test
    fun connectionSecurityDefaults() {
        val security = ConnectionSecurity(encrypted = true, tunnelled = false)
        assertTrue(security.tunnelAvailable)
        assertEquals(emptyList<String>(), security.encryptedModes)
    }

    // --- The warning ---------------------------------------------------------------------------

    @Test
    fun warningIsLoggedOncePerCallWithTheFixedPrefix() {
        val security = ConnectionSecurity(encrypted = false, tunnelled = false)
        val observed = observe {
            CloudConnectionPolicy.enforce(security, cloud, Enforcement.WARN)
        }
        assertNull(observed.thrown)
        assertEquals(
            listOf(
                CapturedLog(
                    level = "WARN",
                    logger = LOGGER,
                    message =
                        "Cloud connection policy not satisfied: " +
                            "Connection from Airbyte Cloud requires SSL encryption or an SSH tunnel.",
                ),
            ),
            observed.logs,
        )

        val threeCalls = observe {
            repeat(3) { CloudConnectionPolicy.enforce(security, cloud, Enforcement.WARN) }
        }
        assertEquals(3, threeCalls.logs.size)
        assertEquals(1, threeCalls.logs.toSet().size)
    }

    @Test
    fun warningHasTheSameTextAsTheRefusal() {
        val variants: List<ConnectionSecurity> =
            listOf(
                ConnectionSecurity(false, false),
                ConnectionSecurity(false, false, tunnelAvailable = false),
                ConnectionSecurity(false, false, encryptedModes = listOf("require", "verify-ca")),
                ConnectionSecurity(false, false, false, listOf("encrypted_verify_certificate")),
            )
        for (security in variants) {
            val refusal: String =
                observe { CloudConnectionPolicy.enforce(security, cloud) }.thrown!!.message!!
            val warning: CapturedLog = observe {
                CloudConnectionPolicy.enforce(security, cloud, Enforcement.WARN)
            }
                .logs
                .single()
            assertEquals("WARN", warning.level)
            assertEquals("${CloudConnectionPolicy.WARNING_PREFIX} $refusal", warning.message)
        }
    }

    @Test
    fun warningIsBuiltFromFixedTextAndModeNamesOnly() {
        // enforce receives four values and no configuration. The whole log line is the prefix,
        // one of the two messages and the mode names the connector listed: nothing else can be
        // in it.
        val security =
            ConnectionSecurity(
                encrypted = false,
                tunnelled = false,
                tunnelAvailable = false,
                encryptedModes = listOf("mode-one", "mode-two"),
            )
        val warning: String = observe {
            CloudConnectionPolicy.enforce(security, cloud, Enforcement.WARN)
        }
            .logs
            .single()
            .message
        val remainder: String =
            warning
                .removePrefix(CloudConnectionPolicy.WARNING_PREFIX + " ")
                .removePrefix(CloudConnectionPolicy.MESSAGE_NO_TUNNEL)
        assertEquals(" Select one of these modes: mode-one, mode-two.", remainder)
    }

    // --- isTunnel ------------------------------------------------------------------------------

    @Test
    fun isTunnelIsFalseWithoutATunnel() {
        val none: SshTunnelMethodConfiguration? = null
        assertFalse(none.isTunnel())
        assertFalse(SshNoTunnelMethod.isTunnel())
        val noTunnel: SshTunnelMethodConfiguration = SshNoTunnelMethod
        assertFalse(noTunnel.isTunnel())
    }

    @Test
    fun isTunnelIsTrueForEachTunnelMethod() {
        val key: SshTunnelMethodConfiguration =
            SshKeyAuthTunnelMethod(
                host = "bastion.example.com",
                port = 22,
                user = "airbyte",
                key = "not a key",
            )
        val password: SshTunnelMethodConfiguration =
            SshPasswordAuthTunnelMethod(
                host = "bastion.example.com",
                port = 22,
                user = "airbyte",
                password = "not a password",
            )
        assertTrue(key.isTunnel())
        assertTrue(password.isTunnel())
    }

    @Test
    fun aTunnelWithoutATunnelSettingIsRefusedWhenItIsStated() {
        // A mistake in the connector, not in a configuration: no configuration error.
        val error =
            assertThrows<IllegalArgumentException> {
                ConnectionSecurity(encrypted = false, tunnelled = true, tunnelAvailable = false)
            }
        assertEquals(
            "tunnelled = true needs tunnelAvailable = true: a connector without an SSH tunnel " +
                "setting cannot have a tunnel",
            error.message,
        )
        // Also for an encrypted connection, and for a copy.
        assertThrows<IllegalArgumentException> {
            ConnectionSecurity(encrypted = true, tunnelled = true, tunnelAvailable = false)
        }
        assertThrows<IllegalArgumentException> {
            ConnectionSecurity(encrypted = false, tunnelled = false, tunnelAvailable = false)
                .copy(tunnelled = true)
        }
        // The three statements that make sense.
        ConnectionSecurity(encrypted = false, tunnelled = true)
        ConnectionSecurity(encrypted = false, tunnelled = false)
        ConnectionSecurity(encrypted = false, tunnelled = false, tunnelAvailable = false)
    }

    @Test
    fun isTunnelFeedsThePolicy() {
        val noTunnel: SshTunnelMethodConfiguration = SshNoTunnelMethod
        val security = ConnectionSecurity(encrypted = false, tunnelled = noTunnel.isTunnel())
        assertThrows<ConfigErrorException> { CloudConnectionPolicy.enforce(security, cloud) }
    }

    private companion object {
        const val LOGGER = "io.airbyte.cdk.security.policy.CloudConnectionPolicy"
    }
}
