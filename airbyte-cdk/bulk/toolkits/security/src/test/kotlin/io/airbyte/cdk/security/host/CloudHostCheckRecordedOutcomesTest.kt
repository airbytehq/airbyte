/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.host

import io.airbyte.cdk.ConfigErrorException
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
 * Runs one table of hosts against [CloudHostCheck] and asserts, for every call, the outcome and the
 * message that `io.airbyte.cdk.check.CloudHostCheck` of the extract-jdbc toolkit gave for the same
 * call.
 *
 * The expected outcomes are in the resource `cloud-host-check-recorded-outcomes.tsv`. They were
 * recorded by running the extract-jdbc object, from
 * `airbyte-cdk/bulk/toolkits/extract-jdbc/src/main/kotlin/io/airbyte/cdk/check/CloudHostCheck.kt`
 * at commit e5795820c09, and are not written by hand. They must be recorded again when that file
 * changes: this module does not compile the extract-jdbc toolkit, so this test does not see such a
 * change. The test and its resource are removed together with the extract-jdbc object.
 */
class CloudHostCheckRecordedOutcomesTest {

    /** What a call did: it returned, or it threw [exception] with [message]. */
    private data class Outcome(val exception: String?, val message: String?)

    /** The recorded table: the names of the calls, and for each host the outcome of each call. */
    private class Recording(val calls: List<String>, val hosts: Map<String, List<Outcome>>)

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

    /** The calls of the recording, made on this toolkit, under the names of the recording. */
    private val validateCalls: Map<String, (String) -> Unit> = buildMap {
        for ((tunnelName, tunnelMethod) in tunnelMethods) {
            for ((deploymentName, featureFlags) in deployments) {
                put("validate: $tunnelName, $deploymentName") { host ->
                    CloudHostCheck.validate(host, tunnelMethod.isTunnel(), featureFlags)
                }
            }
        }
    }

    private val syntaxCalls: Map<String, (String) -> Unit> = buildMap {
        for ((deploymentName, featureFlags) in deployments) {
            put("validateHostSyntax: default message, $deploymentName") { host ->
                CloudHostCheck.validateHostSyntax(host, featureFlags)
            }
        }
        for ((deploymentName, featureFlags) in deployments) {
            put("validateHostSyntax: custom message, $deploymentName") { host ->
                CloudHostCheck.validateHostSyntax(host, featureFlags, CUSTOM_MESSAGE)
            }
        }
    }

    @Test
    fun recordingHasEveryCallForEveryHost() {
        assertEquals((validateCalls.keys + syntaxCalls.keys).toList(), RECORDING.calls)
        assertEquals(HOST_COUNT, RECORDING.hosts.size)
        for ((host, outcomes) in RECORDING.hosts) {
            assertEquals(RECORDING.calls.size, outcomes.size, "'$host'")
        }
    }

    @Test
    fun messagesAreTheRecordedOnes() {
        val messages: Set<String?> = RECORDING.hosts.values.flatten().map { it.message }.toSet()
        assertEquals(
            setOf(
                null,
                CloudHostCheck.LOCAL_HOST_MESSAGE,
                CloudHostCheck.HOST_SYNTAX_MESSAGE,
                CUSTOM_MESSAGE,
            ),
            messages,
        )
    }

    /** One test for each host: every tunnel method in both deployments. */
    @TestFactory fun validateDoesWhatWasRecorded(): List<DynamicTest> = testsFor(validateCalls)

    /** One test for each host: the default and a custom message in both deployments. */
    @TestFactory
    fun validateHostSyntaxDoesWhatWasRecorded(): List<DynamicTest> = testsFor(syntaxCalls)

    /** The table reaches each of the three outcomes, so the comparison covers them all. */
    @Test
    fun tableReachesEveryOutcome() {
        val cloud: Set<FeatureFlag> = deployments.getValue("cloud")
        val hosts: Set<String> = RECORDING.hosts.keys
        val outcomes: Set<Outcome> =
            hosts
                .flatMap { host ->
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
            hosts
                .map { host ->
                    outcomeOf { CloudHostCheck.validateHostSyntax(host, cloud, CUSTOM_MESSAGE) }
                }
                .toSet()
        assertEquals(setOf(Outcome(null, null), Outcome(configError, CUSTOM_MESSAGE)), custom)
    }

    private fun testsFor(calls: Map<String, (String) -> Unit>): List<DynamicTest> =
        RECORDING.hosts.map { (host, recorded) ->
            dynamicTest("'$host'") {
                for ((name, call) in calls) {
                    val expected: Outcome = recorded[RECORDING.calls.indexOf(name)]
                    assertEquals(expected, outcomeOf { call(host) }, name)
                }
            }
        }

    private fun outcomeOf(call: () -> Unit): Outcome =
        try {
            call()
            Outcome(null, null)
        } catch (e: Exception) {
            Outcome(e.javaClass.name, e.message)
        }

    private companion object {
        const val RESOURCE: String = "cloud-host-check-recorded-outcomes.tsv"
        const val CUSTOM_MESSAGE: String = "Enter only the host domain in Host."
        const val HOST_COUNT: Int = 58
        const val NOTHING: String = "-"

        val RECORDING: Recording by lazy { read() }

        /** Reads [RESOURCE]; its first lines describe the format. */
        fun read(): Recording {
            val lines: List<List<String>> =
                CloudHostCheckRecordedOutcomesTest::class
                    .java
                    .getResourceAsStream(RESOURCE)!!
                    .bufferedReader()
                    .useLines { all ->
                        all.filter { it.isNotEmpty() && !it.startsWith("#") }
                            .map { it.split('\t') }
                            .toList()
                    }
            val calls: List<String> = lines.single { it[0] == "calls" }.drop(1)
            val outcomes: Map<String, Outcome> =
                lines
                    .filter { it[0] == "outcome" }
                    .associate { (_, name, exception, message) ->
                        name to
                            Outcome(
                                exception.takeUnless { it == NOTHING },
                                message.takeUnless { it == NOTHING },
                            )
                    }
            val hosts = LinkedHashMap<String, List<Outcome>>()
            for (line in lines.filter { it[0] == "host" }) {
                val quoted: String = line[1]
                check(quoted.length >= 2 && quoted.startsWith('"') && quoted.endsWith('"'))
                val host: String = quoted.substring(1, quoted.length - 1)
                check(hosts.put(host, line.drop(2).map { outcomes.getValue(it) }) == null) {
                    "'$host' is recorded twice"
                }
            }
            return Recording(calls, hosts)
        }
    }
}
