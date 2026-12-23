/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.MiniatureHarness
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * Shows that the cases of the suite can fail with the Microsoft JDBC driver and a real server: the
 * miniature connector breaks one promise at a time, and exactly the cases of that promise fail.
 *
 * All runs share one server, which restarts for each change of a setting. The defects whose cases
 * need the server as it starts run with those cases only, without a restart. One run of the whole
 * suite, the last, has the two defects whose cases need other certificates.
 *
 * Two defects have no form here: the server has no client certificates, so no client key can be
 * printed, and the driver has no setting that verifies the chain without the host name.
 *
 * The test starts a container, so it has the tag `slow`.
 */
@Tag("slow")
@Timeout(value = 15, unit = TimeUnit.MINUTES)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
@Isolated
@ResourceLock(TlsConformanceTest.PRIVATE_FILES_LOCK)
internal class SqlServerConformanceMutationTest {
    @TempDir lateinit var directory: Path

    @ParameterizedTest
    @EnumSource(
        value = Defect::class,
        names =
            [
                "IGNORES_CLOUD_RULE_ON_ONE_OPERATION",
                "LETS_DOWNGRADE_THROUGH",
                "LEAVES_FILE_IN_WORKING_DIRECTORY",
                "WIDENS_FILE_PERMISSIONS",
                "PRINTS_GENERATED_PASSWORD",
                "PRINTS_DRIVER_PROPERTIES",
                "CLAIMS_ENCRYPTION",
            ],
    )
    @Order(1)
    fun `one defect of the connector fails exactly its cases`(defect: Defect) {
        val harness: MiniatureHarness = harness(setOf(defect))
        val report: SuiteReport =
            run(harness) { TlsConformanceResult.caseName(it).substringBefore('/') in FIRST_STATE }
        val expected: Set<String> = expectedFailures(harness).of(defect)

        assertTrue(expected.isNotEmpty(), "$defect has a case")
        assertEquals(expected, report.casesWith(CaseOutcome.FAIL))
        assertEquals(report.result.outcomes.keys - expected, report.casesWith(CaseOutcome.PASS))
        assertEquals(3 * 6 + 2, report.result.outcomes.size)
        assertEquals(0, report.serverChanges, "these cases need no restart")
        println("MUTATION mssql $defect fails ${expected.sorted()}")
    }

    @Test
    @Order(2)
    fun `a connector that does not verify fails exactly the verification cases`() {
        val defects = setOf(Defect.SKIPS_CHAIN_VERIFICATION, Defect.CDC_SKIPS_VERIFICATION)
        val harness: MiniatureHarness = harness(defects)
        val report: SuiteReport = run(harness) { true }
        val verify: String = SqlServerTlsContract.ENCRYPTED_VERIFY_CERTIFICATE

        assertEquals(
            setOf("$verify/verify-chain", "$verify/verify-expired", "$verify/verify-host"),
            expectedFailures(harness).of(Defect.SKIPS_CHAIN_VERIFICATION),
        )
        assertEquals(
            setOf("$verify/cdc"),
            expectedFailures(harness).of(Defect.CDC_SKIPS_VERIFICATION),
        )
        val expected: Set<String> = defects.flatMap { expectedFailures(harness).of(it) }.toSet()
        val skipped: Set<String> =
            SqlServerTlsContract.modes
                .filter { it.encrypts }
                .map { "${it.mode}/tls-required" }
                .toSet()
        assertEquals(expected, report.casesWith(CaseOutcome.FAIL))
        assertEquals(skipped, report.casesWith(CaseOutcome.SKIPPED))
        assertEquals(
            report.result.outcomes.keys - expected - skipped,
            report.casesWith(CaseOutcome.PASS),
        )
        assertEquals(33, report.result.outcomes.size)
        println(
            "MUTATION mssql $defects fails ${expected.sorted()} " +
                "(${report.serverChanges} changes of the server setting, ${report.millis} ms)",
        )
    }

    private fun harness(defects: Set<Defect>): MiniatureHarness =
        MiniatureHarnesses.sqlServer(
            side = Side.SOURCE,
            defects = defects,
            defectOperation = DEFECT_OPERATION,
            shared = fixture,
            workingDirectory = workingDirectory(),
        )

    private fun run(harness: MiniatureHarness, select: (String) -> Boolean): SuiteReport =
        TlsConformanceSuite(
                contract = SqlServerTlsContract,
                harness = harness,
                resultDirectory = directory.resolve("result"),
                workingDirectory = workingDirectory(),
                select = select,
                print = {},
            )
            .report

    private fun workingDirectory(): Path = Files.createDirectories(directory.resolve("work"))

    private fun expectedFailures(harness: MiniatureHarness): ExpectedFailures =
        ExpectedFailures(
            contract = SqlServerTlsContract,
            harness = harness,
            serverWithoutTls = false,
            clientCertificates = false,
            // The driver takes the CA certificate as a trust store with a generated password.
            modesWithGeneratedPassword = setOf(SqlServerTlsContract.ENCRYPTED_VERIFY_CERTIFICATE),
            defectOperation = DEFECT_OPERATION,
        )

    companion object {
        private const val DEFECT_OPERATION = "read"

        /** The cases whose steps all run with the server as it starts. */
        private val FIRST_STATE =
            setOf(
                ConformanceCases.CONNECTS,
                ConformanceCases.CLOUD_RULE,
                ConformanceCases.CLOUD_DOWNGRADE,
                ConformanceCases.FILES,
                ConformanceCases.SECRETS,
            )

        private lateinit var fixture: TlsDatabaseFixture

        @JvmStatic
        @BeforeAll
        @Timeout(value = 30, unit = TimeUnit.MINUTES)
        fun startServer() {
            fixture = MiniatureHarnesses.startSqlServer(TestCertificateAuthority())
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            if (::fixture.isInitialized) fixture.close()
        }
    }
}
