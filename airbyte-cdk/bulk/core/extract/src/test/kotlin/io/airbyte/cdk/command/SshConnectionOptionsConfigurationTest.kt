/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.fakesource.FakeSourceConfigurationFactory
import io.airbyte.cdk.fakesource.FakeSourceConfigurationSpecification
import io.airbyte.cdk.ssh.SshConnectionOptions
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * The SSH keep-alive keys of a source configuration, from the configuration JSON to
 * [SourceConfiguration.sshConnectionOptions]: the JSON is parsed by the
 * [ConfigurationSpecificationSupplier] and built by the factory of the fake source, as a source
 * does it.
 */
class SshConnectionOptionsConfigurationTest {
    private fun configuration(keepAliveJson: String): SourceConfiguration {
        val json = """{"host":"localhost","database":"testdb"$keepAliveJson}"""
        val pojo: FakeSourceConfigurationSpecification =
            ConfigurationSpecificationSupplier(FakeSourceConfigurationSpecification(), json).get()
        return FakeSourceConfigurationFactory().make(pojo)
    }

    @Test
    fun `a configuration without the keys gets the defaults`() {
        assertEquals(SshConnectionOptions.DEFAULT, configuration("").sshConnectionOptions)
        assertEquals(
            SshConnectionOptions(1.seconds, 2.seconds, ZERO),
            configuration("").sshConnectionOptions,
        )
    }

    @Test
    fun `the keys of a configuration override the defaults, whatever the size of the number`() {
        assertEquals(
            SshConnectionOptions(5.seconds, 7.seconds, 10.minutes),
            configuration(
                    ""","session_heartbeat_interval":5000,"global_heartbeat_interval":7000,""" +
                        """"idle_timeout":600000""",
                )
                .sshConnectionOptions,
        )
        assertEquals(
            SshConnectionOptions(3_000_000_000.milliseconds, 2.seconds, ZERO),
            configuration(""","session_heartbeat_interval":3000000000""").sshConnectionOptions,
        )
        assertEquals(
            SshConnectionOptions(1.seconds, ZERO, 1500.milliseconds),
            configuration(""","global_heartbeat_interval":0,"idle_timeout":1.5e3""")
                .sshConnectionOptions,
        )
    }

    @Test
    fun `a value that is refused is a config error with its own message`() {
        for (value in listOf("\"5000\"", "-5000", "5000.5", "31536000001", "true")) {
            val e: ConfigErrorException =
                assertThrows(ConfigErrorException::class.java) {
                    configuration(""","global_heartbeat_interval":$value""")
                }
            assertEquals(
                true,
                e.message!!.startsWith(
                    "The SSH tunnel setting 'global_heartbeat_interval' must be a whole number " +
                        "of milliseconds from 0 to 31536000000 (365 days)",
                ),
                e.message,
            )
        }
    }
}
