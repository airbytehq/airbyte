/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ValidatedJsonUtils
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
    fun testKeyAuthWithEveryOptionalSettingRoundTrip() {
        assertRoundTrip(
            """{"tunnel_method":"SSH_KEY_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","ssh_key":"key","ssh_key_passphrase":"passphrase",""" +
                """"trusted_host_keys":"host key 1\nhost key 2",""" +
                """"trusted_host_ca_keys":"ca key 1\nca key 2"}""",
            SshKeyAuthTunnelMethod(
                host = "bastion",
                port = 2222,
                user = "user",
                key = "key",
                sshKeyPassphrase = "passphrase",
                trustedHostKeys = "host key 1\nhost key 2",
                trustedHostCaKeys = "ca key 1\nca key 2",
            ),
        )
    }

    @Test
    fun testPasswordAuthWithEveryOptionalSettingRoundTrip() {
        assertRoundTrip(
            """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","tunnel_user_password":"password",""" +
                """"trusted_host_keys":"host key 1\nhost key 2",""" +
                """"trusted_host_ca_keys":"ca key 1\nca key 2"}""",
            SshPasswordAuthTunnelMethod(
                host = "bastion",
                port = 2222,
                user = "user",
                password = "password",
                trustedHostKeys = "host key 1\nhost key 2",
                trustedHostCaKeys = "ca key 1\nca key 2",
            ),
        )
    }

    @Test
    fun testOptionalSettingsAreNullInAConfigurationWithoutThem() {
        val keyAuth = SshKeyAuthTunnelMethod("bastion", 2222, "user", "key")
        Assertions.assertNull(keyAuth.sshKeyPassphrase)
        Assertions.assertNull(keyAuth.trustedHostKeys)
        Assertions.assertNull(keyAuth.trustedHostCaKeys)
        val passwordAuth = SshPasswordAuthTunnelMethod("bastion", 2222, "user", "password")
        Assertions.assertNull(passwordAuth.trustedHostKeys)
        Assertions.assertNull(passwordAuth.trustedHostCaKeys)
        // An explicit null in the JSON is the same as an absent key.
        val parsed: SshTunnelMethodConfiguration =
            Jsons.readValue(
                """{"tunnel_method":"SSH_KEY_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                    """"tunnel_user":"user","ssh_key":"key","ssh_key_passphrase":null,""" +
                    """"trusted_host_keys":null,"trusted_host_ca_keys":null}""",
                SshTunnelMethodConfiguration::class.java,
            )
        Assertions.assertEquals(keyAuth, parsed)
    }

    /**
     * Connectors and tests that were compiled before the optional settings existed call the
     * constructors without them. These signatures must stay.
     */
    @Test
    fun testConstructorsWithoutTheOptionalSettingsExist() {
        val string: Class<*> = String::class.java
        val int: Class<*> = Int::class.javaPrimitiveType!!
        val keyAuth: Any =
            SshKeyAuthTunnelMethod::class
                .java
                .getConstructor(string, int, string, string)
                .newInstance("bastion", 2222, "user", "key")
        Assertions.assertEquals(SshKeyAuthTunnelMethod("bastion", 2222, "user", "key"), keyAuth)
        val passwordAuth: Any =
            SshPasswordAuthTunnelMethod::class
                .java
                .getConstructor(string, int, string, string)
                .newInstance("bastion", 2222, "user", "password")
        Assertions.assertEquals(
            SshPasswordAuthTunnelMethod("bastion", 2222, "user", "password"),
            passwordAuth,
        )
    }

    @Test
    fun testPropertiesHolderBuildsEveryVariant() {
        val holder = MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification()
        Assertions.assertEquals(SshNoTunnelMethod, holder.asSshTunnelMethod())
        holder.tunnelHost = "bastion"
        holder.tunnelUser = "user"
        holder.sshKey = "key"
        holder.tunnelUserPassword = "password"
        holder.tunnelMethod = "SSH_KEY_AUTH"
        Assertions.assertEquals(
            SshKeyAuthTunnelMethod("bastion", 22, "user", "key"),
            holder.asSshTunnelMethod(),
        )
        holder.tunnelMethod = "SSH_PASSWORD_AUTH"
        Assertions.assertEquals(
            SshPasswordAuthTunnelMethod("bastion", 22, "user", "password"),
            holder.asSshTunnelMethod(),
        )
        holder.sshKeyPassphrase = "passphrase"
        holder.trustedHostKeys = "host key"
        holder.trustedHostCaKeys = "ca key"
        Assertions.assertEquals(
            SshPasswordAuthTunnelMethod("bastion", 22, "user", "password", "host key", "ca key"),
            holder.asSshTunnelMethod(),
        )
        holder.tunnelMethod = "SSH_KEY_AUTH"
        Assertions.assertEquals(
            SshKeyAuthTunnelMethod(
                "bastion",
                22,
                "user",
                "key",
                "passphrase",
                "host key",
                "ca key",
            ),
            holder.asSshTunnelMethod(),
        )
    }

    @Test
    fun testBastionSettingsAreReadableWithoutKnowingTheVariant() {
        val bastions: List<SshBastionTunnelMethod> =
            listOf(
                SshKeyAuthTunnelMethod(
                    host = "bastion",
                    port = 2222,
                    user = "user",
                    key = "key",
                    trustedHostKeys = "host key",
                    trustedHostCaKeys = "ca key",
                ),
                SshPasswordAuthTunnelMethod(
                    host = "bastion",
                    port = 2222,
                    user = "user",
                    password = "password",
                    trustedHostKeys = "host key",
                    trustedHostCaKeys = "ca key",
                ),
            )
        for (bastion in bastions) {
            Assertions.assertEquals("bastion", bastion.host)
            Assertions.assertEquals(2222, bastion.port)
            Assertions.assertEquals("user", bastion.user)
            Assertions.assertEquals("host key", bastion.trustedHostKeys)
            Assertions.assertEquals("ca key", bastion.trustedHostCaKeys)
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
    private fun parse(variant: String, settings: String): SshTunnelMethodConfiguration {
        val login: String =
            if (variant == "SSH_KEY_AUTH") """"ssh_key":"key""""
            else """"tunnel_user_password":"pw""""
        return ValidatedJsonUtils.parseUnvalidated(
            """{"tunnel_method":"$variant","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user",$login,$settings}""",
            SshTunnelMethodConfiguration::class.java,
        )
    }

    @Test
    fun testAMisspelledTrustOrPassphraseSettingIsRefused() {
        val either = "'trusted_host_keys' or 'trusted_host_ca_keys'"
        val misspelled: List<Pair<String, String>> =
            listOf(
                "trusted_host_key" to either,
                "trustedHostKeys" to either,
                "TRUSTED_HOSTKEYS" to either,
                "trusted_keys" to either,
                "trusted_host_ca_key" to "'trusted_host_ca_keys'",
                "trustedHostCaKeys" to "'trusted_host_ca_keys'",
                "trusted_ca_keys" to "'trusted_host_ca_keys'",
                "ssh_key_pass_phrase" to "'ssh_key_passphrase'",
                "sshKeyPassphrase" to "'ssh_key_passphrase'",
                "passphrase" to "'ssh_key_passphrase'",
            )
        for (variant in listOf("SSH_KEY_AUTH", "SSH_PASSWORD_AUTH")) {
            for ((name, meant) in misspelled) {
                val error =
                    Assertions.assertThrows(
                        ConfigErrorException::class.java,
                        {
                            parse(variant, """"$name":"ssh-ed25519 AAAA"""")
                        },
                    ) {
                        "$variant accepted $name"
                    }
                Assertions.assertEquals(
                    "SSH Tunnel Method: '$name' is not a setting. Did you mean $meant? Settings " +
                        "that are not known are ignored, and ignoring this one would leave the " +
                        "jump server unverified or the private key unread.",
                    error.message,
                )
                // The value is not repeated.
                Assertions.assertFalse(error.message!!.contains("AAAA"))
            }
        }
        // The JSON library itself wraps the refusal; the configuration parser unwraps it.
        val wrapped =
            Assertions.assertThrows(Exception::class.java) {
                Jsons.readValue(
                    """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"b","tunnel_port":1,""" +
                        """"tunnel_user":"u","tunnel_user_password":"p","trusted_host_key":"k"}""",
                    SshTunnelMethodConfiguration::class.java,
                )
            }
        Assertions.assertTrue(
            generateSequence<Throwable>(wrapped) { it.cause }.any { it is ConfigErrorException },
        )
    }

    @Test
    fun testOtherUnknownSettingsAreIgnoredAsBefore() {
        // A key that an older version wrote, and the settings of the other variant, which a form
        // may leave behind when the method is switched.
        val key: SshTunnelMethodConfiguration =
            parse(
                "SSH_KEY_AUTH",
                """"some_old_setting":"x","tunnel_user_password":"old","trusted_host_keys":"k"""",
            )
        Assertions.assertEquals(
            SshKeyAuthTunnelMethod("bastion", 2222, "user", "key", trustedHostKeys = "k"),
            key,
        )
        val password: SshTunnelMethodConfiguration =
            parse(
                "SSH_PASSWORD_AUTH",
                """"some_old_setting":"x","ssh_key":"old","ssh_key_passphrase":"old"""",
            )
        Assertions.assertEquals(
            SshPasswordAuthTunnelMethod("bastion", 2222, "user", "pw"),
            password,
        )
        // No tunnel has nothing to misspell.
        Assertions.assertEquals(
            SshNoTunnelMethod,
            ValidatedJsonUtils.parseUnvalidated(
                """{"tunnel_method":"NO_TUNNEL","trusted_host_key":"k"}""",
                SshTunnelMethodConfiguration::class.java,
            ),
        )
    }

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
