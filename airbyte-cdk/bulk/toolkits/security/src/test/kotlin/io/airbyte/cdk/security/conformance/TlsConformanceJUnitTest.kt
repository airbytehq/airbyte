/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.FakeDialect
import io.airbyte.cdk.security.conformance.miniature.FakeTlsDatabase
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.testkit.engine.EngineExecutionResults
import org.junit.platform.testkit.engine.EngineTestKit
import org.junit.platform.testkit.engine.Event

/**
 * [TlsConformanceTest] as JUnit runs it: one dynamic test for each case, named by the id of the
 * case, and how each outcome of a case shows as the result of its test.
 *
 * The suites below run inside this test only, through the test kit of the JUnit Platform. Each has
 * the miniature connector and the in-memory database.
 *
 * They close `PrivateMaterialFiles.process` and collect the standard output of the JVM, so no other
 * test class runs at the same time. The suites are isolated inside the test kit only; this class
 * says it for the engine that runs it.
 */
@Isolated
@ResourceLock(TlsConformanceTest.PRIVATE_FILES_LOCK)
internal class TlsConformanceJUnitTest {
    @Test
    fun `every case is a dynamic test with its id as the name`() {
        val results: EngineExecutionResults = execute(ConformingSuite::class.java)
        val expected: List<String> =
            listOf(TlsConformanceTest.RUN) +
                SqlServerTlsContract.modes.flatMap { mode ->
                    listOf(
                            "connects",
                            "tls-required",
                            "verify-chain",
                            "verify-expired",
                            "verify-host",
                            "cloud-rule/check",
                            "cloud-rule/write",
                        )
                        .plus(listOf("cloud-downgrade").filter { mode.encrypts })
                        .plus(listOf("files", "secrets"))
                        .map { "${mode.mode}/$it" }
                } +
                TlsConformanceTest.KNOWN_GAPS

        assertEquals(expected, names(results.testEvents().started().list()))
        assertEquals(expected, names(results.testEvents().succeeded().list()))
        assertEquals(
            SqlServerTlsContract.modes.map { it.mode },
            names(
                results.containerEvents().started().list().filter {
                    it.testDescriptor.uniqueId.lastSegment.type == "dynamic-container"
                },
            ),
        )
        assertTrue(Files.exists(directory.resolve("conforming/mssql-destination.json")))
    }

    @Test
    fun `a failing case fails its test, a gap and a skipped case are aborted`() {
        val results: EngineExecutionResults = execute(SuiteWithFindings::class.java)

        assertEquals(
            listOf(
                // The connector lets the user parameter through.
                "encrypted_trust_server_certificate/cloud-downgrade",
                // Declared as a known gap, and it passes.
                "encrypted_verify_certificate/connects",
                // The gap `unencrypted/no-such-case`.
                TlsConformanceTest.KNOWN_GAPS,
            ),
            names(results.testEvents().failed().list()),
        )
        assertEquals(
            listOf(
                // The server of this suite cannot run without TLS.
                "encrypted_trust_server_certificate/tls-required",
                "encrypted_verify_certificate/tls-required",
                // The same defect, declared as a known gap.
                "encrypted_verify_certificate/cloud-downgrade",
            ),
            names(results.testEvents().aborted().list()),
        )
        val messages: Map<String, String> =
            (results.testEvents().failed().list() + results.testEvents().aborted().list())
                .associate { event ->
                    event.testDescriptor.displayName to
                        event
                            .getRequiredPayload(
                                org.junit.platform.engine.TestExecutionResult::class.java,
                            )
                            .throwable
                            .get()
                            .message
                            .orEmpty()
                }
        assertEquals(
            "encrypted_trust_server_certificate/cloud-downgrade\n" +
                "- check on Airbyte Cloud with the parameter encrypt succeeded, and the server " +
                "reports the session as not encrypted",
            messages["encrypted_trust_server_certificate/cloud-downgrade"],
        )
        assertEquals(
            "encrypted_verify_certificate/connects\n" +
                "The case passes, but it is declared as a known gap (stale, issue/2). " +
                "Remove it from knownGaps.",
            messages["encrypted_verify_certificate/connects"],
        )
        assertEquals(
            "These known gaps name no case of the suite. Remove them from knownGaps: " +
                "unencrypted/no-such-case",
            messages[TlsConformanceTest.KNOWN_GAPS],
        )
        assertEquals(
            "the fake server cannot run without TLS",
            messages["encrypted_verify_certificate/tls-required"],
        )
        assertEquals(
            "Known gap: parameter not filtered (issue/1)\n" +
                "- check on Airbyte Cloud with the parameter encrypt succeeded, and the server " +
                "reports the session as not encrypted",
            messages["encrypted_verify_certificate/cloud-downgrade"],
        )
    }

    @Test
    fun `when the database does not start, the run fails once and the cases are aborted`() {
        val results: EngineExecutionResults = execute(SuiteWithoutDatabase::class.java)

        assertEquals(
            listOf(TlsConformanceTest.RUN),
            names(results.testEvents().failed().list()),
        )
        assertEquals(1, SuiteWithoutDatabase.starts)
        assertEquals(emptyList<String>(), names(results.testEvents().succeeded().list()))
        assertEquals(29 + 1, results.testEvents().aborted().count())
    }

    @Test
    fun `the suite of a connector is isolated from the other test classes`() {
        assertTrue(TlsConformanceTest::class.java.isAnnotationPresent(Isolated::class.java))
        // A subclass, which is what a connector writes, has the annotation too.
        for (suite in
            listOf(
                ConformingSuite::class.java,
                PostgresSourceConformanceSelfTest::class.java,
                SqlServerConformanceSelfTest::class.java,
            )) {
            assertTrue(suite.isAnnotationPresent(Isolated::class.java), suite.name)
        }
    }

    private fun execute(suite: Class<*>): EngineExecutionResults =
        EngineTestKit.engine("junit-jupiter")
            .selectors(selectClass(suite))
            .configurationParameter(InsideTheTestKit.PARAMETER, "true")
            .execute()

    private fun names(events: List<Event>): List<String> = events.map {
        it.testDescriptor.displayName
    }

    /** Lets a suite run only when this test starts it. */
    class InsideTheTestKit : ExecutionCondition {
        override fun evaluateExecutionCondition(
            context: ExtensionContext,
        ): ConditionEvaluationResult =
            if (context.getConfigurationParameter(PARAMETER).isPresent) {
                ConditionEvaluationResult.enabled("started by TlsConformanceJUnitTest")
            } else {
                ConditionEvaluationResult.disabled("runs inside TlsConformanceJUnitTest only")
            }

        companion object {
            const val PARAMETER = "io.airbyte.cdk.security.conformance.inside-the-test-kit"
        }
    }

    @ExtendWith(InsideTheTestKit::class)
    class ConformingSuite :
        TlsConformanceTest(
            SqlServerTlsContract,
            MiniatureHarnesses.fake(FakeDialect(SqlServerTlsContract), Side.DESTINATION),
        ) {
        override val resultDirectory: Path
            get() = directory.resolve("conforming")
    }

    @ExtendWith(InsideTheTestKit::class)
    class SuiteWithFindings :
        TlsConformanceTest(
            SqlServerTlsContract,
            MiniatureHarnesses.fake(
                fake = FakeDialect(SqlServerTlsContract),
                side = Side.DESTINATION,
                defects = setOf(Defect.LETS_DOWNGRADE_THROUGH),
                knownGaps =
                    setOf(
                        KnownGap(
                            "encrypted_verify_certificate/cloud-downgrade",
                            "parameter not filtered",
                            "issue/1",
                            finding = "reports the session as not encrypted",
                        ),
                        KnownGap(
                            "encrypted_verify_certificate/connects",
                            "stale",
                            "issue/2",
                            finding = "expected success",
                        ),
                        KnownGap("unencrypted/no-such-case", "unknown", "issue/3", "any"),
                    ),
                database = { FakeTlsDatabase(it, withoutTls = false) },
            ),
        ) {
        override val resultDirectory: Path
            get() = directory.resolve("findings")
    }

    @ExtendWith(InsideTheTestKit::class)
    class SuiteWithoutDatabase :
        TlsConformanceTest(
            SqlServerTlsContract,
            MiniatureHarnesses.fake(
                fake = FakeDialect(SqlServerTlsContract),
                side = Side.DESTINATION,
                database = {
                    starts++
                    throw IllegalStateException("no container runtime")
                },
            ),
        ) {
        override val resultDirectory: Path
            get() = directory.resolve("no-database")

        companion object {
            var starts = 0
        }
    }

    companion object {
        /**
         * Where the suites of this class write their results. JUnit creates the directory before
         * the first test and removes it after the last.
         */
        @TempDir @JvmStatic lateinit var directory: Path
    }
}
