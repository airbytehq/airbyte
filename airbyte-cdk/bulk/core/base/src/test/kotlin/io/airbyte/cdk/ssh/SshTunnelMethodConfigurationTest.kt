/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.util.Jsons
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class SshTunnelMethodConfigurationTest {

    @Test
    fun testNoTunnelRoundTrip() {
        assertRoundTrip("""{"tunnel_method":"NO_TUNNEL"}""", SshNoTunnelMethod)
    }

    @Test
    fun testKeyAuthRoundTrip() {
        assertRoundTrip(
            """{"tunnel_method":"SSH_KEY_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","ssh_key":"key"}""",
            SshKeyAuthTunnelMethod("bastion", 2222, "user", "key"),
        )
    }

    @Test
    fun testPasswordAuthRoundTrip() {
        assertRoundTrip(
            """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","tunnel_user_password":"password"}""",
            SshPasswordAuthTunnelMethod("bastion", 2222, "user", "password"),
        )
    }

    @Test
    fun testBastionSettingsAreReadableWithoutKnowingTheVariant() {
        val bastions: List<SshBastionTunnelMethod> =
            listOf(
                SshKeyAuthTunnelMethod("bastion", 2222, "user", "key"),
                SshPasswordAuthTunnelMethod("bastion", 2222, "user", "password"),
            )
        for (bastion in bastions) {
            Assertions.assertEquals("bastion", bastion.host)
            Assertions.assertEquals(2222, bastion.port)
            Assertions.assertEquals("user", bastion.user)
        }
    }

    @Test
    fun testMissingRequiredKeyIsRefused() {
        for (key in listOf("tunnel_host", "tunnel_port", "tunnel_user", "ssh_key")) {
            val json =
                Jsons.objectNode().apply {
                    put("tunnel_method", "SSH_KEY_AUTH")
                    put("tunnel_host", "bastion")
                    put("tunnel_port", 2222)
                    put("tunnel_user", "user")
                    put("ssh_key", "key")
                    remove(key)
                }
            Assertions.assertThrows(
                Exception::class.java,
                {
                    Jsons.treeToValue(json, SshTunnelMethodConfiguration::class.java)
                },
            ) {
                "a tunnel configuration without $key was accepted"
            }
        }
    }

    /** Parses [json], compares with [expected], then serializes it back to the same JSON. */
    private fun assertRoundTrip(json: String, expected: SshTunnelMethodConfiguration) {
        val parsed: SshTunnelMethodConfiguration =
            Jsons.readValue(json, SshTunnelMethodConfiguration::class.java)
        Assertions.assertEquals(expected, parsed)
        val serialized: JsonNode =
            Jsons.readTree(
                Jsons.writerFor(SshTunnelMethodConfiguration::class.java)
                    .writeValueAsString(parsed),
            )
        Assertions.assertEquals(Jsons.readTree(json), serialized)
    }
}
