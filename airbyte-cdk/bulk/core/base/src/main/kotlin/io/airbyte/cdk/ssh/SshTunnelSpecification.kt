/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.annotation.JsonGetter
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import com.fasterxml.jackson.annotation.JsonSetter
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaTitle
import io.micronaut.context.annotation.ConfigurationBuilder

/** JSON key of the SSH tunnel setting in a connector configuration. */
const val SSH_TUNNEL_METHOD_KEY: String = "tunnel_method"

/**
 * Adds the `tunnel_method` setting to a connector specification.
 *
 * The CDK owns everything about the setting except its position in the connector's form: the JSON
 * key, the title, the description, the variants and their settings
 * ([SshTunnelMethodConfiguration]), the defaults, and the binding of the Micronaut properties
 * `airbyte.connector.config.tunnel_method.*`. A setting which the CDK adds to a variant therefore
 * appears in the specification of every connector that uses this interface, with no connector code.
 *
 * A connector specification gets the setting and its state through class delegation:
 * ```
 * @ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
 * @JsonPropertyOrder("host", "ssl_mode", "tunnel_method")
 * class MySpecification :
 *     ConfigurationSpecification(), SshTunnelSpecification by SshTunnelSpecificationState() {
 *
 *     @JsonSchemaInject(json = """{"order":5,"group":"security"}""")
 *     override fun getTunnelMethodValue(): SshTunnelMethodConfiguration? =
 *         super.getTunnelMethodValue()
 * }
 * ```
 *
 * The override of [getTunnelMethodValue] is optional. It carries the `order` and the `group` of the
 * setting in this connector's form. It inherits the JSON key, the title and the description. To
 * list `tunnel_method` in the `required` properties of the specification, declare the non-null
 * return type in the override and return [sshTunnelMethod].
 *
 * The connector configuration factory reads the value from [sshTunnelMethod].
 *
 * Three rules for the connector specification class:
 * 1. Do not override [sshTunnelProperties]. Micronaut does not inherit [ConfigurationBuilder] from
 *    an overridden member: an override which does not repeat the annotation stops the binding of
 *    `airbyte.connector.config.tunnel_method.*`, with no error.
 * 2. A [com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject] on an override replaces the
 *    one on the overridden member; the two are not merged. This is why [getTunnelMethodValue] has
 *    none here, and why flags such as `airbyte_secret` and `multiline` are on the settings inside
 *    the variants, where a connector cannot drop them.
 * 3. List every property that has no backing field in the class, such as `tunnel_method`, in
 *    [com.fasterxml.jackson.annotation.JsonPropertyOrder]. Jackson puts the properties that are not
 *    listed in the order in which the JVM returns the methods of the class, and that order can
 *    change from one run to the next when there are two or more of them.
 *
 * A connector specification which declares the `tunnel_method` members itself, as every connector
 * did before this interface existed, continues to work without change.
 */
interface SshTunnelSpecification {
    /**
     * Receives the Micronaut properties `airbyte.connector.config.tunnel_method.*`, which unit
     * tests typically set in place of a JSON configuration.
     */
    @get:JsonIgnore
    @get:ConfigurationBuilder(configurationPrefix = SSH_TUNNEL_METHOD_KEY)
    val sshTunnelProperties: MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification

    /** The `tunnel_method` object of the JSON configuration; null if the JSON has none. */
    @get:JsonIgnore var sshTunnelJson: SshTunnelMethodConfiguration?

    /** Called by Jackson with the `tunnel_method` object of the JSON configuration. */
    @JsonSetter(SSH_TUNNEL_METHOD_KEY)
    fun setTunnelMethodValue(value: SshTunnelMethodConfiguration?) {
        sshTunnelJson = value
    }

    /**
     * The `tunnel_method` property, as Jackson and the JSON schema generator see it. Override it to
     * set the position of the setting in the connector's form.
     */
    @JsonGetter(SSH_TUNNEL_METHOD_KEY)
    @JsonSchemaTitle("SSH Tunnel Method")
    @JsonPropertyDescription(
        "Whether to initiate an SSH tunnel before connecting to the database, " +
            "and if so, which kind of authentication to use.",
    )
    fun getTunnelMethodValue(): SshTunnelMethodConfiguration? = sshTunnelMethod()

    /**
     * The configured tunnel method: the one of the JSON configuration if it has one, else the one
     * of the Micronaut properties, which is [SshNoTunnelMethod] when none is set.
     */
    fun sshTunnelMethod(): SshTunnelMethodConfiguration =
        sshTunnelJson ?: sshTunnelProperties.asSshTunnelMethod()
}

/**
 * The state of [SshTunnelSpecification]. A connector specification class delegates to a new
 * instance: `SshTunnelSpecification by SshTunnelSpecificationState()`.
 */
class SshTunnelSpecificationState : SshTunnelSpecification {
    override val sshTunnelProperties =
        MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification()

    override var sshTunnelJson: SshTunnelMethodConfiguration? = null
}
