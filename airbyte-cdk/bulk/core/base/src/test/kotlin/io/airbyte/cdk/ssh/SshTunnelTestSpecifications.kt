/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.annotation.JsonGetter
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyDescription
import com.fasterxml.jackson.annotation.JsonPropertyOrder
import com.fasterxml.jackson.annotation.JsonSetter
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaInject
import com.kjetland.jackson.jsonSchema.annotations.JsonSchemaTitle
import io.airbyte.cdk.command.CONNECTOR_CONFIG_PREFIX
import io.airbyte.cdk.command.ConfigurationSpecification
import io.micronaut.context.annotation.ConfigurationBuilder
import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Requires

/*
 * Connector specifications for SshTunnelSpecificationTest. Each one is what a connector could
 * write. They are compiled apart from SshTunnelSpecification, as a connector is: the Micronaut
 * annotation processor only sees the compiled interface.
 *
 * The beans are only loaded in the SSH_TUNNEL_TEST_ENV environment, so that the other tests of this
 * module never see more than one bean for airbyte.connector.config.
 */
const val SSH_TUNNEL_TEST_ENV = "ssh-tunnel-specification-test"

/** A second shared setting, to test that [SshTunnelSpecification] composes with another one. */
interface ExtraSettingSpecification {
    @get:JsonProperty("extra_setting")
    @get:JsonSchemaTitle("Extra Setting")
    @get:JsonPropertyDescription("A second shared setting.")
    @get:JsonSchemaInject(json = """{"always_show":true}""")
    var extraSetting: String?
}

class ExtraSettingSpecificationState : ExtraSettingSpecification {
    override var extraSetting: String? = null
}

/** What every test specification has, so that the tests can treat them alike. */
sealed class TestSpecification : ConfigurationSpecification() {
    @JsonProperty("host") @JsonSchemaInject(json = """{"order":1}""") var host: String = "localhost"

    abstract fun tunnel(): SshTunnelMethodConfiguration?
}

/** The recommended use: delegation, and an override which only gives the position in the form. */
@JsonSchemaTitle("Test Specification")
@JsonPropertyOrder("host", "tunnel_method", "extra_setting")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class OrderedTestSpecification :
    TestSpecification(),
    SshTunnelSpecification by SshTunnelSpecificationState(),
    ExtraSettingSpecification by ExtraSettingSpecificationState() {

    @JsonSchemaInject(json = """{"order":5}""")
    override fun getTunnelMethodValue(): SshTunnelMethodConfiguration? =
        super.getTunnelMethodValue()

    @get:JsonSchemaInject(json = """{"order":6}""") override var extraSetting: String? = null

    override fun tunnel() = sshTunnelMethod()
}

/** Delegation with nothing else: the class body says nothing about the tunnel. */
@JsonSchemaTitle("Test Specification")
@JsonPropertyOrder("host", "tunnel_method", "extra_setting")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class DelegatedTestSpecification :
    TestSpecification(),
    SshTunnelSpecification by SshTunnelSpecificationState(),
    ExtraSettingSpecification by ExtraSettingSpecificationState() {
    override fun tunnel() = sshTunnelMethod()
}

/** The override has a non-null return type, which makes `tunnel_method` a required property. */
@JsonSchemaTitle("Test Specification")
@JsonPropertyOrder("host", "tunnel_method")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class RequiredTestSpecification :
    TestSpecification(), SshTunnelSpecification by SshTunnelSpecificationState() {

    @JsonSchemaInject(json = """{"order":5,"group":"security"}""")
    override fun getTunnelMethodValue(): SshTunnelMethodConfiguration = sshTunnelMethod()

    override fun tunnel() = sshTunnelMethod()
}

/** The properties are listed in the reverse order of [OrderedTestSpecification]. */
@JsonSchemaTitle("Test Specification")
@JsonPropertyOrder("extra_setting", "tunnel_method", "host")
class ReversedTestSpecification :
    TestSpecification(),
    SshTunnelSpecification by SshTunnelSpecificationState(),
    ExtraSettingSpecification by ExtraSettingSpecificationState() {
    override fun tunnel() = sshTunnelMethod()
}

/** No delegation; the override of the properties holder repeats `@ConfigurationBuilder`. */
@JsonSchemaTitle("Test Specification")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class AnnotatedOverrideTestSpecification : TestSpecification(), SshTunnelSpecification {
    @JsonIgnore
    @ConfigurationBuilder(configurationPrefix = "tunnel_method")
    override val sshTunnelProperties =
        MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification()

    override var sshTunnelJson: SshTunnelMethodConfiguration? = null

    override fun tunnel() = sshTunnelMethod()
}

/** No delegation; the override of the properties holder does not repeat the annotation. */
@JsonSchemaTitle("Test Specification")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class UnannotatedOverrideTestSpecification : TestSpecification(), SshTunnelSpecification {
    override val sshTunnelProperties =
        MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification()

    override var sshTunnelJson: SshTunnelMethodConfiguration? = null

    override fun tunnel() = sshTunnelMethod()
}

/**
 * The members that connectors declared themselves before [SshTunnelSpecification] existed. This
 * form must continue to work, with the same specification and the same behavior.
 */
@JsonSchemaTitle("Test Specification")
@JsonPropertyOrder("host", "tunnel_method")
@ConfigurationProperties(CONNECTOR_CONFIG_PREFIX)
@Requires(env = [SSH_TUNNEL_TEST_ENV])
class HandWrittenTestSpecification : TestSpecification() {
    @JsonIgnore
    @ConfigurationBuilder(configurationPrefix = "tunnel_method")
    val tunnelMethod = MicronautPropertiesFriendlySshTunnelMethodConfigurationSpecification()

    @JsonIgnore var tunnelMethodJson: SshTunnelMethodConfiguration? = null

    @JsonSetter("tunnel_method")
    fun setTunnelMethodValue(value: SshTunnelMethodConfiguration?) {
        tunnelMethodJson = value
    }

    @JsonGetter("tunnel_method")
    @JsonSchemaTitle("SSH Tunnel Method")
    @JsonPropertyDescription(
        "Whether to initiate an SSH tunnel before connecting to the database," +
            " and if so, which kind of authentication to use.",
    )
    @JsonSchemaInject(json = """{"order":5}""")
    fun getTunnelMethodValue(): SshTunnelMethodConfiguration? =
        tunnelMethodJson ?: tunnelMethod.asSshTunnelMethod()

    override fun tunnel() = getTunnelMethodValue()
}
