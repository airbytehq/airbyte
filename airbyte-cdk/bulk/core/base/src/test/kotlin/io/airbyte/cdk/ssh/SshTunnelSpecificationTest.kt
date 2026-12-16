/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.ConfigurationSpecificationSupplier
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.util.Jsons
import io.airbyte.cdk.util.ResourceUtils
import io.micronaut.context.ApplicationContext
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class SshTunnelSpecificationTest {

    // ----- Generated specification -----

    @Test
    fun testGeneratedSpecification() {
        val expected: JsonNode = Jsons.readTree(ResourceUtils.readResource(EXPECTED_SPEC))
        // The comparison of the text also covers the order of the properties.
        Assertions.assertEquals(
            Jsons.writerWithDefaultPrettyPrinter().writeValueAsString(expected),
            Jsons.writerWithDefaultPrettyPrinter()
                .writeValueAsString(schemaOf(OrderedTestSpecification::class.java)),
        )
    }

    @Test
    fun testTunnelMethodSchemaIsTheSameAsWithHandWrittenMembers() {
        val handWritten: JsonNode = tunnelMethodSchemaOf(HandWrittenTestSpecification::class.java)
        Assertions.assertEquals(
            Jsons.writeValueAsString(handWritten),
            Jsons.writeValueAsString(tunnelMethodSchemaOf(OrderedTestSpecification::class.java)),
        )
        // Without an override, only the position in the form is missing.
        val handWrittenWithoutOrder: JsonNode =
            (handWritten.deepCopy<JsonNode>() as ObjectNode).apply { remove("order") }
        Assertions.assertEquals(
            Jsons.writeValueAsString(handWrittenWithoutOrder),
            Jsons.writeValueAsString(tunnelMethodSchemaOf(DelegatedTestSpecification::class.java)),
        )
    }

    @Test
    fun testOverrideSetsThePositionAndTheGroup() {
        val schema: JsonNode = tunnelMethodSchemaOf(RequiredTestSpecification::class.java)
        Assertions.assertEquals(5, schema["order"].asInt())
        Assertions.assertEquals("security", schema["group"].asText())
        Assertions.assertEquals("SSH Tunnel Method", schema["title"].asText())
        Assertions.assertEquals(
            tunnelMethodSchemaOf(HandWrittenTestSpecification::class.java)["description"],
            schema["description"],
        )
    }

    @Test
    fun testRequiredFollowsTheNullabilityOfTheOverride() {
        fun required(specClass: Class<*>): List<String> =
            schemaOf(specClass)["required"]?.map { it.asText() } ?: emptyList()
        Assertions.assertFalse(
            SSH_TUNNEL_METHOD_KEY in required(DelegatedTestSpecification::class.java),
        )
        Assertions.assertFalse(
            SSH_TUNNEL_METHOD_KEY in required(OrderedTestSpecification::class.java),
        )
        Assertions.assertFalse(
            SSH_TUNNEL_METHOD_KEY in required(HandWrittenTestSpecification::class.java),
        )
        Assertions.assertTrue(
            SSH_TUNNEL_METHOD_KEY in required(RequiredTestSpecification::class.java),
        )
    }

    // ----- JSON configurations -----

    @ParameterizedTest
    @MethodSource("jsonCases")
    fun testJsonConfiguration(
        specClass: Class<out TestSpecification>,
        tunnelJson: String,
        expected: SshTunnelMethodConfiguration,
    ) {
        val json = """{"host":"db","tunnel_method":$tunnelJson}"""
        val parsed: TestSpecification = ValidatedJsonUtils.parseOne(specClass, json)
        Assertions.assertEquals("db", parsed.host)
        Assertions.assertEquals(expected, parsed.tunnel())
        // The specification serializes back to the configuration that it came from: the members
        // which hold the state of the tunnel setting do not become JSON properties.
        Assertions.assertEquals(Jsons.readTree(json), Jsons.valueToTree<JsonNode>(parsed))
    }

    @ParameterizedTest
    @MethodSource("allSpecClasses")
    fun testJsonConfigurationWithoutTunnelMethod(specClass: Class<out TestSpecification>) {
        val parsed: TestSpecification =
            ValidatedJsonUtils.parseUnvalidated("""{"host":"db"}""", specClass)
        Assertions.assertEquals("db", parsed.host)
        Assertions.assertEquals(SshNoTunnelMethod, parsed.tunnel())
    }

    @Test
    fun testJsonConfigurationWithASecondSharedSetting() {
        val json = """{"host":"db","tunnel_method":$PASSWORD_AUTH_JSON,"extra_setting":"extra"}"""
        for (specClass in
            listOf(
                OrderedTestSpecification::class.java,
                DelegatedTestSpecification::class.java,
                ReversedTestSpecification::class.java,
            )) {
            val parsed: TestSpecification = ValidatedJsonUtils.parseOne(specClass, json)
            Assertions.assertEquals(PASSWORD_AUTH, parsed.tunnel())
            Assertions.assertEquals("extra", (parsed as ExtraSettingSpecification).extraSetting)
            Assertions.assertEquals(Jsons.readTree(json), Jsons.valueToTree<JsonNode>(parsed))
        }
    }

    @Test
    fun testJsonConfigurationWinsOverTheProperties() {
        val spec = DelegatedTestSpecification()
        spec.sshTunnelProperties.tunnelMethod = "SSH_PASSWORD_AUTH"
        spec.sshTunnelProperties.tunnelHost = "other"
        spec.sshTunnelProperties.tunnelUser = "other"
        spec.sshTunnelProperties.tunnelUserPassword = "other"
        spec.setTunnelMethodValue(KEY_AUTH)
        Assertions.assertEquals(KEY_AUTH, spec.sshTunnelMethod())
        Assertions.assertEquals(KEY_AUTH, spec.getTunnelMethodValue())
    }

    // ----- Micronaut properties -----

    @ParameterizedTest
    @MethodSource("propertyCases")
    fun testMicronautProperties(
        specClass: Class<out TestSpecification>,
        tunnelProperties: Map<String, String>,
        expected: SshTunnelMethodConfiguration,
    ) {
        withBean(specClass, tunnelProperties) { bean: TestSpecification ->
            Assertions.assertEquals("db", bean.host)
            Assertions.assertEquals(expected, bean.tunnel())
            // ConfigurationSpecificationSupplier serializes the bean and parses the result.
            val supplied: TestSpecification = ConfigurationSpecificationSupplier(bean).get()
            Assertions.assertEquals("db", supplied.host)
            Assertions.assertEquals(expected, supplied.tunnel())
        }
    }

    @ParameterizedTest
    @MethodSource("bindingSpecClasses")
    fun testMicronautPropertiesWithoutTunnelMethod(specClass: Class<out TestSpecification>) {
        withBean(specClass, emptyMap()) { bean: TestSpecification ->
            Assertions.assertEquals(SshNoTunnelMethod, bean.tunnel())
            Assertions.assertEquals(
                SshNoTunnelMethod,
                ConfigurationSpecificationSupplier(bean).get().tunnel(),
            )
        }
    }

    @Test
    fun testMicronautPropertiesWithASecondSharedSetting() {
        val properties = PASSWORD_AUTH_PROPERTIES + ("extra_setting" to "extra")
        for (specClass in
            listOf(OrderedTestSpecification::class.java, DelegatedTestSpecification::class.java)) {
            withBean(specClass, properties) { bean: TestSpecification ->
                Assertions.assertEquals(PASSWORD_AUTH, bean.tunnel())
                Assertions.assertEquals("extra", (bean as ExtraSettingSpecification).extraSetting)
            }
        }
    }

    // ----- The three rules in the documentation of SshTunnelSpecification -----

    /**
     * Rule 1. Micronaut does not inherit `@ConfigurationBuilder` from an overridden member. A
     * specification which overrides the properties holder and does not repeat the annotation gets
     * no tunnel properties, and no error either.
     */
    @Test
    fun testOverrideWithoutConfigurationBuilderDoesNotBind() {
        withBean(UnannotatedOverrideTestSpecification::class.java, PASSWORD_AUTH_PROPERTIES) {
            bean: TestSpecification ->
            Assertions.assertEquals("db", bean.host)
            Assertions.assertEquals(SshNoTunnelMethod, bean.tunnel())
        }
        withBean(AnnotatedOverrideTestSpecification::class.java, PASSWORD_AUTH_PROPERTIES) {
            bean: TestSpecification ->
            Assertions.assertEquals(PASSWORD_AUTH, bean.tunnel())
        }
    }

    /**
     * Rule 2. An override keeps the annotations that it does not repeat (JSON key, title,
     * description) and replaces the ones that it repeats. A `@JsonSchemaInject` that sets the
     * position therefore drops what the shared getter injected, here `always_show`.
     */
    @Test
    fun testOverrideReplacesJsonSchemaInject() {
        val inherited: JsonNode =
            schemaOf(DelegatedTestSpecification::class.java)["properties"]["extra_setting"]
        Assertions.assertEquals("Extra Setting", inherited["title"].asText())
        Assertions.assertEquals("A second shared setting.", inherited["description"].asText())
        Assertions.assertTrue(inherited["always_show"].asBoolean())
        Assertions.assertNull(inherited["order"])

        val overridden: JsonNode =
            schemaOf(OrderedTestSpecification::class.java)["properties"]["extra_setting"]
        Assertions.assertEquals("Extra Setting", overridden["title"].asText())
        Assertions.assertEquals("A second shared setting.", overridden["description"].asText())
        Assertions.assertEquals(6, overridden["order"].asInt())
        Assertions.assertNull(overridden["always_show"])
    }

    /**
     * Rule 2, continued. The flags of the tunnel settings are inside the variants, so an override
     * of the `tunnel_method` getter with its own `@JsonSchemaInject` keeps all of them.
     */
    @Test
    fun testOverrideKeepsTheFlagsOfTheTunnelSettings() {
        for (specClass in
            listOf(OrderedTestSpecification::class.java, RequiredTestSpecification::class.java)) {
            val flags: Map<String, List<String>> = flagsOf(tunnelMethodSchemaOf(specClass))
            Assertions.assertEquals(EXPECTED_FLAGS, flags, specClass.simpleName)
        }
    }

    /**
     * Rule 3. `tunnel_method` and `extra_setting` have no backing field in these classes. Their
     * order is the one of `@JsonPropertyOrder`, whatever the order of the methods of the class.
     */
    @Test
    fun testJsonPropertyOrderSetsTheOrderOfTheProperties() {
        fun propertyNames(specClass: Class<*>): List<String> =
            schemaOf(specClass)["properties"].fieldNames().asSequence().toList()
        Assertions.assertEquals(
            listOf("host", "tunnel_method", "extra_setting"),
            propertyNames(DelegatedTestSpecification::class.java),
        )
        Assertions.assertEquals(
            listOf("extra_setting", "tunnel_method", "host"),
            propertyNames(ReversedTestSpecification::class.java),
        )
        val json = """{"host":"db","tunnel_method":$KEY_AUTH_JSON,"extra_setting":"extra"}"""
        val reversed: ReversedTestSpecification =
            ValidatedJsonUtils.parseOne(ReversedTestSpecification::class.java, json)
        Assertions.assertEquals(
            listOf("extra_setting", "tunnel_method", "host"),
            Jsons.valueToTree<JsonNode>(reversed).fieldNames().asSequence().toList(),
        )
    }

    private fun <T : TestSpecification> withBean(
        specClass: Class<T>,
        tunnelProperties: Map<String, String>,
        block: (T) -> Unit,
    ) {
        val properties: Map<String, Any> =
            mapOf("$CONFIG_PREFIX.host" to "db") +
                tunnelProperties.mapKeys { "$CONFIG_PREFIX.${it.key}" }
        ApplicationContext.run(properties, SSH_TUNNEL_TEST_ENV).use { context ->
            block(context.getBean(specClass))
        }
    }

    private fun schemaOf(specClass: Class<*>): JsonNode =
        ValidatedJsonUtils.generateAirbyteJsonSchema(specClass)

    private fun tunnelMethodSchemaOf(specClass: Class<*>): JsonNode =
        schemaOf(specClass)["properties"][SSH_TUNNEL_METHOD_KEY]

    /** Maps each flag to the settings which have it, for all variants together. */
    private fun flagsOf(tunnelMethodSchema: JsonNode): Map<String, List<String>> =
        listOf("airbyte_secret", "multiline").associateWith { flag: String ->
            tunnelMethodSchema["oneOf"]
                .flatMap { variant: JsonNode ->
                    val variantName: String =
                        variant["properties"]["tunnel_method"]["default"].asText()
                    variant["properties"]
                        .properties()
                        .filter { it.value[flag]?.asBoolean() == true }
                        .map { "$variantName.${it.key}" }
                }
                .sorted()
        }

    companion object {
        const val EXPECTED_SPEC = "ssh/expected-spec.json"
        const val CONFIG_PREFIX = "airbyte.connector.config"

        const val KEY_AUTH_JSON =
            """{"tunnel_method":"SSH_KEY_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","ssh_key":"key"}"""
        val KEY_AUTH = SshKeyAuthTunnelMethod("bastion", 2222, "user", "key")
        val KEY_AUTH_PROPERTIES: Map<String, String> =
            mapOf(
                "tunnel_method.tunnel_method" to "SSH_KEY_AUTH",
                "tunnel_method.tunnel_host" to "bastion",
                "tunnel_method.tunnel_port" to "2222",
                "tunnel_method.tunnel_user" to "user",
                "tunnel_method.ssh_key" to "key",
            )

        const val PASSWORD_AUTH_JSON =
            """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"bastion",""" +
                """"tunnel_port":2222,"tunnel_user":"user","tunnel_user_password":"password"}"""
        val PASSWORD_AUTH = SshPasswordAuthTunnelMethod("bastion", 2222, "user", "password")
        val PASSWORD_AUTH_PROPERTIES: Map<String, String> =
            mapOf(
                "tunnel_method.tunnel_method" to "SSH_PASSWORD_AUTH",
                "tunnel_method.tunnel_host" to "bastion",
                "tunnel_method.tunnel_port" to "2222",
                "tunnel_method.tunnel_user" to "user",
                "tunnel_method.tunnel_user_password" to "password",
            )

        // The same two, with every optional setting.
        const val KEY_AUTH_FULL_JSON =
            """{"tunnel_method":"SSH_KEY_AUTH","tunnel_host":"bastion","tunnel_port":2222,""" +
                """"tunnel_user":"user","ssh_key":"key","ssh_key_passphrase":"passphrase",""" +
                """"trusted_host_keys":"host key 1\nhost key 2",""" +
                """"trusted_host_ca_keys":"ca key 1\nca key 2"}"""
        val KEY_AUTH_FULL =
            SshKeyAuthTunnelMethod(
                host = "bastion",
                port = 2222,
                user = "user",
                key = "key",
                sshKeyPassphrase = "passphrase",
                trustedHostKeys = "host key 1\nhost key 2",
                trustedHostCaKeys = "ca key 1\nca key 2",
            )
        val KEY_AUTH_FULL_PROPERTIES: Map<String, String> =
            KEY_AUTH_PROPERTIES +
                mapOf(
                    "tunnel_method.ssh_key_passphrase" to "passphrase",
                    "tunnel_method.trusted_host_keys" to "host key 1\nhost key 2",
                    "tunnel_method.trusted_host_ca_keys" to "ca key 1\nca key 2",
                )

        const val PASSWORD_AUTH_FULL_JSON =
            """{"tunnel_method":"SSH_PASSWORD_AUTH","tunnel_host":"bastion",""" +
                """"tunnel_port":2222,"tunnel_user":"user","tunnel_user_password":"password",""" +
                """"trusted_host_keys":"host key 1\nhost key 2",""" +
                """"trusted_host_ca_keys":"ca key 1\nca key 2"}"""
        val PASSWORD_AUTH_FULL =
            SshPasswordAuthTunnelMethod(
                host = "bastion",
                port = 2222,
                user = "user",
                password = "password",
                trustedHostKeys = "host key 1\nhost key 2",
                trustedHostCaKeys = "ca key 1\nca key 2",
            )
        val PASSWORD_AUTH_FULL_PROPERTIES: Map<String, String> =
            PASSWORD_AUTH_PROPERTIES +
                mapOf(
                    "tunnel_method.trusted_host_keys" to "host key 1\nhost key 2",
                    "tunnel_method.trusted_host_ca_keys" to "ca key 1\nca key 2",
                )

        const val NO_TUNNEL_JSON = """{"tunnel_method":"NO_TUNNEL"}"""
        val NO_TUNNEL_PROPERTIES: Map<String, String> =
            mapOf("tunnel_method.tunnel_method" to "NO_TUNNEL")

        /** The trusted keys are public keys: they are multi-line text, and they are not secrets. */
        val EXPECTED_FLAGS: Map<String, List<String>> =
            mapOf(
                "airbyte_secret" to
                    listOf(
                        "SSH_KEY_AUTH.ssh_key",
                        "SSH_KEY_AUTH.ssh_key_passphrase",
                        "SSH_PASSWORD_AUTH.tunnel_user_password",
                    ),
                "multiline" to
                    listOf(
                        "SSH_KEY_AUTH.ssh_key",
                        "SSH_KEY_AUTH.trusted_host_ca_keys",
                        "SSH_KEY_AUTH.trusted_host_keys",
                        "SSH_PASSWORD_AUTH.trusted_host_ca_keys",
                        "SSH_PASSWORD_AUTH.trusted_host_keys",
                    ),
            )

        /** The specifications which get the tunnel properties from Micronaut. */
        private val specClassesWhichBind: List<Class<out TestSpecification>> =
            listOf(
                OrderedTestSpecification::class.java,
                DelegatedTestSpecification::class.java,
                RequiredTestSpecification::class.java,
                AnnotatedOverrideTestSpecification::class.java,
                HandWrittenTestSpecification::class.java,
            )

        @JvmStatic
        fun bindingSpecClasses(): Stream<Class<out TestSpecification>> =
            specClassesWhichBind.stream()

        @JvmStatic
        fun allSpecClasses(): Stream<Class<out TestSpecification>> =
            (specClassesWhichBind +
                    ReversedTestSpecification::class.java +
                    UnannotatedOverrideTestSpecification::class.java)
                .stream()

        @JvmStatic
        fun jsonCases(): Stream<Arguments> =
            allSpecClasses().flatMap { specClass ->
                Stream.of(
                    Arguments.of(specClass, NO_TUNNEL_JSON, SshNoTunnelMethod),
                    Arguments.of(specClass, KEY_AUTH_JSON, KEY_AUTH),
                    Arguments.of(specClass, PASSWORD_AUTH_JSON, PASSWORD_AUTH),
                    Arguments.of(specClass, KEY_AUTH_FULL_JSON, KEY_AUTH_FULL),
                    Arguments.of(specClass, PASSWORD_AUTH_FULL_JSON, PASSWORD_AUTH_FULL),
                )
            }

        @JvmStatic
        fun propertyCases(): Stream<Arguments> =
            specClassesWhichBind.stream().flatMap { specClass ->
                Stream.of(
                    Arguments.of(specClass, NO_TUNNEL_PROPERTIES, SshNoTunnelMethod),
                    Arguments.of(specClass, KEY_AUTH_PROPERTIES, KEY_AUTH),
                    Arguments.of(specClass, PASSWORD_AUTH_PROPERTIES, PASSWORD_AUTH),
                    Arguments.of(specClass, KEY_AUTH_FULL_PROPERTIES, KEY_AUTH_FULL),
                    Arguments.of(specClass, PASSWORD_AUTH_FULL_PROPERTIES, PASSWORD_AUTH_FULL),
                )
            }
    }
}
