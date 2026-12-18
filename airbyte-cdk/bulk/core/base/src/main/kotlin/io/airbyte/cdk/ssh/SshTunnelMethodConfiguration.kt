/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonValue
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaDefault
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaDescription
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaTitle
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.CONNECTOR_CONFIG_PREFIX
import io.micronaut.context.annotation.ConfigurationProperties

/** Union type for SSH tunnel method configuration in connector configurations. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "tunnel_method")
@JsonSubTypes(
    JsonSubTypes.Type(value = SshNoTunnelMethod::class, name = "NO_TUNNEL"),
    JsonSubTypes.Type(value = SshKeyAuthTunnelMethod::class, name = "SSH_KEY_AUTH"),
    JsonSubTypes.Type(value = SshPasswordAuthTunnelMethod::class, name = "SSH_PASSWORD_AUTH"),
)
@JsonSchemaTitle("SSH Tunnel Method")
@JsonSchemaDescription(
    "Whether to initiate an SSH tunnel before connecting to the database, " +
        "and if so, which kind of authentication to use.",
)
sealed interface SshTunnelMethodConfiguration

/** Connects to the database directly, without a tunnel. */
@JsonSchemaTitle("No Tunnel")
@JsonSchemaDescription("No ssh tunnel needed to connect to database")
data object SshNoTunnelMethod : SshTunnelMethodConfiguration

/**
 * The variants of [SshTunnelMethodConfiguration] which open a tunnel through an SSH bastion, also
 * called a jump server.
 *
 * The settings that every such variant has are declared here once: the JSON key, the title and the
 * description of each one. Jackson and the JSON schema generator apply the annotations of these
 * getters to the constructor properties which override them in the variants. A variant only adds
 * the `@JsonSchemaInject` of a setting whose position in the form is not the same in every variant.
 */
sealed interface SshBastionTunnelMethod : SshTunnelMethodConfiguration {
    /** Host name of the SSH bastion. */
    @get:JsonProperty("tunnel_host", required = true)
    @get:JsonSchemaTitle("SSH Tunnel Jump Server Host")
    @get:JsonPropertyDescription("Hostname of the jump server host that allows inbound ssh tunnel.")
    @get:JsonSchemaInject(json = """{"order":1}""")
    val host: String

    /** Port on which the SSH bastion accepts SSH connections. */
    @get:JsonProperty("tunnel_port", required = true)
    @get:JsonSchemaTitle("SSH Connection Port")
    @get:JsonPropertyDescription(
        "Port on the proxy/jump server that accepts inbound ssh connections.",
    )
    @get:JsonSchemaInject(json = """{"order":2,"minimum": 0,"maximum": 65536}""")
    @get:JsonSchemaDefault("22")
    val port: Int

    /** User name for the login on the SSH bastion. */
    @get:JsonProperty("tunnel_user", required = true)
    @get:JsonSchemaTitle("SSH Login Username")
    @get:JsonPropertyDescription("OS-level username for logging into the jump server host")
    @get:JsonSchemaInject(json = """{"order":3}""")
    val user: String

    /**
     * The public host keys that identify the SSH bastion, one per line, as the user gave them. Null
     * or blank when the user gave none.
     */
    @get:JsonProperty("trusted_host_keys")
    @get:JsonSchemaTitle("Trusted Host Keys")
    @get:JsonPropertyDescription(
        "Public host key or keys of the jump server, one per line, as printed by ssh-keyscan " +
            "or as found in a known_hosts file. When set, the connector connects only if the " +
            "jump server presents one of these keys. Every key listed is trusted for this jump " +
            "server, whatever host name its line carries. When empty, the connector accepts " +
            "any host key and logs its fingerprint.",
    )
    val trustedHostKeys: String?

    /**
     * The public keys of the certificate authorities whose host certificates identify the SSH
     * bastion, one per line, as the user gave them. Null or blank when the user gave none.
     */
    @get:JsonProperty("trusted_host_ca_keys")
    @get:JsonSchemaTitle("Trusted Host CA Keys")
    @get:JsonPropertyDescription(
        "Public key or keys of the certificate authority that signs the SSH host certificate " +
            "of the jump server, one per line. When set, the connector accepts a jump server " +
            "that presents a valid host certificate signed by one of these keys.",
    )
    val trustedHostCaKeys: String?
}

/**
 * Opens a tunnel through an SSH bastion; the login uses a private key.
 *
 * The constructor has overloads without the trailing optional settings, for callers that were
 * compiled before these settings existed.
 */
@JsonSchemaTitle("SSH Key Authentication")
@JsonSchemaDescription("Connect through a jump server tunnel host using username and ssh key")
data class SshKeyAuthTunnelMethod
@JvmOverloads
constructor(
    override val host: String,
    override val port: Int,
    override val user: String,
    @get:JsonProperty("ssh_key", required = true)
    @param:JsonProperty("ssh_key", required = true)
    @JsonSchemaTitle("SSH Private Key")
    @JsonPropertyDescription(
        "Private key of the OS-level user on the jump server host. The connector reads RSA, " +
            "ECDSA, and Ed25519 keys in the OpenSSH, PEM, and PKCS#8 formats. A key protected " +
            "by a passphrase also needs SSH Private Key Passphrase.",
    )
    @JsonSchemaInject(json = """{"order":4,"multiline":true,"airbyte_secret": true}""")
    val key: String,
    @get:JsonProperty("ssh_key_passphrase")
    @param:JsonProperty("ssh_key_passphrase")
    @JsonSchemaTitle("SSH Private Key Passphrase")
    @JsonPropertyDescription(
        "Passphrase that protects the SSH private key. " +
            "Leave empty if the key has no passphrase.",
    )
    @JsonSchemaInject(json = """{"order":5,"airbyte_secret": true}""")
    val sshKeyPassphrase: String? = null,
    @get:JsonSchemaInject(json = """{"order":6,"multiline":true}""")
    override val trustedHostKeys: String? = null,
    @get:JsonSchemaInject(json = """{"order":7,"multiline":true}""")
    override val trustedHostCaKeys: String? = null,
) : SshBastionTunnelMethod {
    /** Called by Jackson for a key that is no setting of this variant, see [refuseMisspelling]. */
    @JsonAnySetter
    @Suppress("unused")
    internal fun setUnknownSetting(name: String, @Suppress("UNUSED_PARAMETER") value: Any?) {
        refuseMisspelling(name, settingsOfOtherVariants = setOf("tunnel_user_password"))
    }

    /** Never prints the private key or its passphrase. */
    override fun toString(): String =
        "SshKeyAuthTunnelMethod(host=$host, port=$port, user=$user, " +
            "key=${describeSetting(key)}, sshKeyPassphrase=${describeSetting(sshKeyPassphrase)}, " +
            "trustedHostKeys=${describeSetting(trustedHostKeys)}, " +
            "trustedHostCaKeys=${describeSetting(trustedHostCaKeys)})"
}

/**
 * Opens a tunnel through an SSH bastion; the login uses a password.
 *
 * The constructor has overloads without the trailing optional settings, for callers that were
 * compiled before these settings existed.
 */
@JsonSchemaTitle("Password Authentication")
@JsonSchemaDescription(
    "Connect through a jump server tunnel host using username and password authentication",
)
data class SshPasswordAuthTunnelMethod
@JvmOverloads
constructor(
    override val host: String,
    override val port: Int,
    override val user: String,
    @get:JsonProperty("tunnel_user_password", required = true)
    @param:JsonProperty("tunnel_user_password", required = true)
    @JsonSchemaTitle("Password")
    @JsonPropertyDescription("OS-level password for logging into the jump server host")
    @JsonSchemaInject(json = """{"order":4,"airbyte_secret": true}""")
    val password: String,
    @get:JsonSchemaInject(json = """{"order":5,"multiline":true}""")
    override val trustedHostKeys: String? = null,
    @get:JsonSchemaInject(json = """{"order":6,"multiline":true}""")
    override val trustedHostCaKeys: String? = null,
) : SshBastionTunnelMethod {
    /** Called by Jackson for a key that is no setting of this variant, see [refuseMisspelling]. */
    @JsonAnySetter
    @Suppress("unused")
    internal fun setUnknownSetting(name: String, @Suppress("UNUSED_PARAMETER") value: Any?) {
        refuseMisspelling(name, settingsOfOtherVariants = setOf("ssh_key", "ssh_key_passphrase"))
    }

    /** Never prints the password. */
    override fun toString(): String =
        "SshPasswordAuthTunnelMethod(host=$host, port=$port, user=$user, " +
            "password=${describeSetting(password)}, " +
            "trustedHostKeys=${describeSetting(trustedHostKeys)}, " +
            "trustedHostCaKeys=${describeSetting(trustedHostCaKeys)})"
}

/**
 * Refuses a key of the `tunnel_method` object that is no setting of the variant and looks like one
 * of the settings that decide which bastion is trusted or how the private key is read.
 *
 * Unknown keys are ignored when a configuration is read, and they stay ignored here in general: a
 * saved configuration may carry keys that an older version wrote. But `trusted_host_key`, or
 * `trustedHostKeys`, in place of `trusted_host_keys` would silently mean that no host key is
 * trusted, that is, that every host key is accepted. So a key whose name, without regard to case
 * and to `_`, starts with `trusted` or contains `passphrase` is a config error that names the key
 * and the settings it may stand for. A setting of the other SSH variant, spelled as it is there, is
 * a leftover and not a misspelling.
 */
private fun refuseMisspelling(name: String, settingsOfOtherVariants: Set<String>) {
    if (name in settingsOfOtherVariants) return
    val normalized: String = name.lowercase().replace("_", "")
    val candidates: List<String> =
        when {
            normalized.contains("passphrase") -> listOf("ssh_key_passphrase")
            normalized.startsWith("trusted") && normalized.contains("ca") ->
                listOf("trusted_host_ca_keys")
            normalized.startsWith("trusted") -> listOf("trusted_host_keys", "trusted_host_ca_keys")
            else -> return
        }
    throw ConfigErrorException(
        "SSH Tunnel Method: '$name' is not a setting. Did you mean " +
            "${candidates.joinToString(" or ") { "'$it'" }}? Settings that are not known are " +
            "ignored, and ignoring this one would leave the jump server unverified or the " +
            "private key unread.",
    )
}

/** `set` or `unset`: what `toString()` prints in place of the value of a setting. */
private fun describeSetting(value: String?): String = if (value.isNullOrBlank()) "unset" else "set"

/**
 * Receives the Micronaut properties `airbyte.connector.config.tunnel_method.*`, which unit tests
 * typically set in place of a JSON configuration, and builds the tunnel method from them.
 */
@ConfigurationProperties("$CONNECTOR_CONFIG_PREFIX.tunnel_method")
class MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification {
    var tunnelMethod: String = "NO_TUNNEL"
    var tunnelHost: String? = null
    var tunnelPort: Int = 22
    var tunnelUser: String? = null
    var sshKey: String? = null
    var tunnelUserPassword: String? = null
    var sshKeyPassphrase: String? = null
    var trustedHostKeys: String? = null
    var trustedHostCaKeys: String? = null

    @JsonValue
    fun asSshTunnelMethod(): SshTunnelMethodConfiguration =
        when (tunnelMethod) {
            "NO_TUNNEL" -> SshNoTunnelMethod
            "SSH_KEY_AUTH" ->
                SshKeyAuthTunnelMethod(
                    host = tunnelHost!!,
                    port = tunnelPort,
                    user = tunnelUser!!,
                    key = sshKey!!,
                    sshKeyPassphrase = sshKeyPassphrase,
                    trustedHostKeys = trustedHostKeys,
                    trustedHostCaKeys = trustedHostCaKeys,
                )
            "SSH_PASSWORD_AUTH" ->
                SshPasswordAuthTunnelMethod(
                    host = tunnelHost!!,
                    port = tunnelPort,
                    user = tunnelUser!!,
                    password = tunnelUserPassword!!,
                    trustedHostKeys = trustedHostKeys,
                    trustedHostCaKeys = trustedHostCaKeys,
                )
            else -> throw ConfigErrorException("invalid value $tunnelMethod")
        }
}
