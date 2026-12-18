/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.MiniatureHarness
import io.airbyte.cdk.security.fixtures.postgres.PostgresTlsFixture
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * Shows that every case of the suite can fail, with the PostgreSQL JDBC driver and a real server:
 * the miniature connector breaks one promise at a time, and exactly the cases of that promise fail.
 *
 * All runs share one server; each run is the whole suite of a source.
 *
 * The test starts a container, so it has the tag `slow`.
 */
@Tag("slow")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
@Isolated
@ResourceLock(TlsConformanceTest.PRIVATE_FILES_LOCK)
internal class PostgresConformanceMutationTest {
    @TempDir lateinit var directory: Path

    @ParameterizedTest
    @EnumSource(Defect::class)
    fun `one defect of the connector fails exactly its cases`(defect: Defect) {
        val harness: MiniatureHarness = harness(setOf(defect))
        val report: SuiteReport = run(harness)
        val expected: Set<String> = expectedFailures(harness).of(defect)

        assertTrue(expected.isNotEmpty(), "$defect has a case")
        assertEquals(expected, report.casesWith(CaseOutcome.FAIL))
        assertEquals(report.result.outcomes.keys - expected, report.casesWith(CaseOutcome.PASS))
        assertEquals(67, report.result.outcomes.size)
        println("MUTATION postgres $defect fails ${expected.sorted()}")
    }

    @Test
    fun `the connector without a defect passes every case on the same server`() {
        val report: SuiteReport = run(harness(emptySet()))

        assertEquals(report.result.outcomes.keys, report.casesWith(CaseOutcome.PASS))
        assertEquals(67, report.result.outcomes.size)
        assertTrue(report.result.succeeded)
    }

    @Test
    fun `a known gap is a gap while the case fails and fails the suite once it passes`() {
        val gap =
            KnownGap(
                "verify-full/verify-host",
                "the host name is not verified",
                "https://example.com/issues/1",
                finding = "a certificate for another host name",
            )

        val failing: SuiteReport =
            run(harness(setOf(Defect.SKIPS_HOST_NAME_CHECK), knownGaps = setOf(gap)))
        assertEquals(setOf(gap.caseId), failing.casesWith(CaseOutcome.GAP))
        assertEquals(emptySet<String>(), failing.casesWith(CaseOutcome.FAIL))
        assertTrue(failing.result.succeeded)

        val fixed: SuiteReport = run(harness(emptySet(), knownGaps = setOf(gap)))
        assertEquals(setOf(gap.caseId), fixed.casesWith(CaseOutcome.STALE_GAP))
        assertEquals(
            fixed.result.outcomes.keys - gap.caseId,
            fixed.casesWith(CaseOutcome.PASS),
        )
        assertFalse(fixed.result.succeeded, "a known gap that passes fails the suite")
    }

    private fun harness(
        defects: Set<Defect>,
        knownGaps: Set<KnownGap> = emptySet(),
    ): MiniatureHarness =
        MiniatureHarnesses.postgres(
            side = Side.SOURCE,
            defects = defects,
            defectOperation = DEFECT_OPERATION,
            knownGaps = knownGaps,
            shared = fixture,
            workingDirectory = workingDirectory(),
        )

    private fun run(harness: MiniatureHarness): SuiteReport =
        TlsConformanceSuite(
                contract = PostgresTlsContract,
                harness = harness,
                resultDirectory = directory.resolve("result"),
                workingDirectory = workingDirectory(),
                print = {},
            )
            .report

    private fun workingDirectory(): Path = Files.createDirectories(directory.resolve("work"))

    private fun expectedFailures(harness: MiniatureHarness): ExpectedFailures =
        ExpectedFailures(
            contract = PostgresTlsContract,
            harness = harness,
            serverWithoutTls = true,
            clientCertificates = true,
            // The driver takes the client identity as a key store with a generated password.
            modesWithGeneratedPassword =
                setOf(PostgresTlsContract.VERIFY_CA, PostgresTlsContract.VERIFY_FULL),
            defectOperation = DEFECT_OPERATION,
        )

    companion object {
        private const val DEFECT_OPERATION = "read"
        private lateinit var fixture: PostgresTlsFixture

        @JvmStatic
        @BeforeAll
        @Timeout(value = 5, unit = TimeUnit.MINUTES)
        fun startServer() {
            fixture = PostgresTlsFixture.start(TestCertificateAuthority())
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            if (::fixture.isInitialized) fixture.close()
        }
    }
}
