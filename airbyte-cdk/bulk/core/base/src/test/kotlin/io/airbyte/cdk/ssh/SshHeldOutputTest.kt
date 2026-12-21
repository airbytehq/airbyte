/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ssh.SshHeldOutputProgram.CONNECTIONS_DURING_THE_GAP
import io.airbyte.cdk.ssh.SshHeldOutputProgram.LINE_AFTER
import io.airbyte.cdk.ssh.SshHeldOutputProgram.LINE_BEFORE
import io.airbyte.cdk.ssh.SshHeldOutputProgram.LINE_WHILE_HELD
import io.airbyte.cdk.ssh.SshHeldOutputProgram.REPORT_PREFIX
import io.airbyte.cdk.ssh.SshHeldOutputProgram.RESET_WHILE_WRITING
import io.airbyte.cdk.ssh.SshHeldOutputProgram.SILENT_BASTION
import io.airbyte.cdk.util.Jsons
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * A tunnel is re-established while nobody reads the standard output of the connector, with the log
 * configuration that connectors run with.
 *
 * A connector logs to its standard output, and a log call does not return while that output is not
 * read. The SSH library logs warnings about a failing session on the threads that close it, so with
 * a log call that waits the session is never closed, or its local port is never freed, and the
 * tunnel stays down for as long as the output is held. The log configuration of the CDK therefore
 * writes the lines of the SSH library without making their callers wait.
 *
 * The tests of this JVM run with `log4j2-test.xml`, which is not what a connector runs with. Each
 * test here starts [SshHeldOutputProgram] in a JVM of its own, with `log4j2.xml`, and does not read
 * its standard output until the program says that the tunnel is back.
 */
@Timeout(value = 3, unit = TimeUnit.MINUTES)
class SshHeldOutputTest {
    /** What the program said on its standard error, and what it wrote to its standard output. */
    private class Outcome(val facts: List<String>, val output: List<String>, val exitCode: Int?) {
        fun fact(name: String): String? =
            facts.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

        override fun toString(): String = "exit code $exitCode, facts $facts"
    }

    /** `log4j2.xml` of the CDK: the one log configuration on the class path of a connector. */
    private fun connectorLogConfiguration(): URL {
        val found: List<URL> = javaClass.classLoader.getResources("log4j2.xml").toList()
        assertEquals(1, found.size, found.toString())
        return found.single()
    }

    private fun run(scenario: String): Outcome {
        val java: String = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        // The class path of this JVM, in an argument file: it is long.
        val classPath: String = System.getProperty("java.class.path").replace("\\", "\\\\")
        val arguments: Path = Files.createTempFile("ssh-held-output", ".args")
        Files.writeString(arguments, "-cp\n\"$classPath\"\n")
        try {
            // What the launcher of a connector image passes: the log configuration, here by the
            // address of the one `log4j2.xml` on the class path, and a buffer for a whole line.
            val builder =
                ProcessBuilder(
                    java,
                    "@$arguments",
                    "-Dlog4j2.configurationFile=${connectorLogConfiguration()}",
                    "-Dlog4j.encoder.byteBufferSize=32768",
                    "-DLOG_LEVEL=INFO",
                    "-Xmx512m",
                    SshHeldOutputProgram::class.java.name,
                    scenario,
                )
            return run(builder)
        } finally {
            Files.deleteIfExists(arguments)
        }
    }

    private fun run(builder: ProcessBuilder): Outcome {
        val process: Process = builder.start()
        val facts = CopyOnWriteArrayList<String>()
        val output = CopyOnWriteArrayList<String>()
        val released = CountDownLatch(1)
        val errorReader =
            Thread(
                {
                    process.errorStream.bufferedReader().forEachLine { line ->
                        if (line.startsWith(REPORT_PREFIX)) {
                            val fact: String = line.removePrefix(REPORT_PREFIX)
                            facts.add(fact)
                            if (fact == "release" || fact.startsWith("failed=")) {
                                released.countDown()
                            }
                        } else {
                            System.err.println("[held-output program] $line")
                        }
                    }
                    // The program ended, whatever it said.
                    released.countDown()
                },
                "held-output-facts",
            )
        errorReader.isDaemon = true
        errorReader.start()
        try {
            // The standard output of the program is not read before it asks for that.
            assertTrue(released.await(90, TimeUnit.SECONDS), "The program said only $facts")
            val outputReader =
                Thread(
                    { process.inputStream.bufferedReader().forEachLine { output.add(it) } },
                    "held-output-lines",
                )
            outputReader.isDaemon = true
            outputReader.start()
            val ended: Boolean = process.waitFor(60, TimeUnit.SECONDS)
            if (ended) {
                outputReader.join(10_000)
                errorReader.join(10_000)
            }
            return Outcome(
                facts.toList(),
                output.toList(),
                if (ended) process.exitValue() else null,
            )
        } finally {
            process.destroyForcibly()
        }
    }

    /** The `log.message` of every log line of [output] that ends with [text], in order. */
    private fun logMessages(output: List<String>, text: String): List<String> =
        output
            .filter { it.startsWith("{\"type\":\"LOG\"") && it.contains(text) }
            .map { line ->
                val log: JsonNode = Jsons.readTree(line)["log"]
                assertEquals("WARN", log["level"].asText(), line)
                log["message"].asText()
            }
            .filter { it.endsWith(" $text") }

    @ParameterizedTest
    @ValueSource(strings = [CONNECTIONS_DURING_THE_GAP, RESET_WHILE_WRITING, SILENT_BASTION])
    fun `a tunnel is re-established while the output of the connector is not read`(
        scenario: String,
    ) {
        val outcome: Outcome = run(scenario)
        val said: String = outcome.toString()
        println("The program for $scenario ended with $said")
        // The program ran with the log configuration of a connector, and its output was held.
        val configuration: String = outcome.fact("configuration").orEmpty()
        assertTrue(configuration.endsWith("log4j2.xml"), said)
        assertTrue(outcome.fact("held-after-records")!!.toLong() > 0, said)
        // A log call of the SSH library returned. One of a connector did not: every other logger
        // writes as it always did, and waits.
        assertEquals("true", outcome.fact("library-log-calls-returned"), said)
        assertEquals("false", outcome.fact("connector-log-call-returned"), said)
        // The tunnel came back on its local port while the output was still held.
        val back: String = outcome.fact("re-established-while-held").orEmpty()
        assertTrue(back.startsWith("true "), said)
        assertEquals("false", outcome.fact("connector-log-call-returned-while-held"), said)
        // Once the output was read again, everything that waited went on, and the program ended.
        assertEquals("true", outcome.fact("output-read-again"), said)
        assertTrue(outcome.fact("re-established-after-release").orEmpty().startsWith("true "), said)
        assertTrue("done" in outcome.facts, said)
        assertEquals(0, outcome.exitCode, said)

        // The lines of the SSH library and of its I/O library are written like every other line:
        // the same layout, the level, and the thread, class, method and line of the caller.
        val program = "i.a.c.s.SshHeldOutputProgram"
        val before: List<String> = logMessages(outcome.output, LINE_BEFORE)
        assertEquals(3, before.size, outcome.output.take(20).toString())
        val callerOnMain = Regex("WARN main ${Regex.escape(program)}\\(run\\):\\d+ .*")
        before.forEach { assertTrue(callerOnMain.matches(it), it) }
        // None of the lines that were logged while the output was held is lost here: the two of
        // the SSH library were kept until the output was read again.
        val whileHeld: List<String> = logMessages(outcome.output, LINE_WHILE_HELD)
        assertEquals(3, whileHeld.size, whileHeld.toString())
        val callerOnLibraryThread =
            Regex("WARN held-output-library-log ${Regex.escape(program)}\\(run.*\\):\\d+ .*")
        assertEquals(2, whileHeld.count { callerOnLibraryThread.matches(it) }, whileHeld.toString())
        assertEquals(3, logMessages(outcome.output, LINE_AFTER).size)
        // Whole lines reached the output: no record and no log line was cut by another.
        outcome.output
            .filter { it.startsWith("{") }
            .forEach { assertTrue(Jsons.readTree(it).isObject) }
    }
}
