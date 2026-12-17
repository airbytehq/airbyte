/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.FakeTlsDatabase
import io.airbyte.cdk.security.fixtures.LocalAddresses
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.host.CloudHostCheck
import io.airbyte.cdk.security.material.PrivateMaterialFiles
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The conformance suite itself, against the miniature connector and a database that exists in
 * memory only: which cases it generates, in which order it changes the server, how it reports
 * skipped cases and known gaps, and that every case fails when the connector breaks the promise the
 * case stands for.
 *
 * The same connector runs with the real drivers in the tests that have the tag `slow`.
 */
@ResourceLock(TlsConformanceTest.PRIVATE_FILES_LOCK)
internal class TlsConformanceSuiteTest {
    @TempDir lateinit var directory: Path

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("contractsAndSides")
    fun `a connector that conforms passes every case`(contract: TlsContract, side: Side) {
        val run = FakeRun(directory, contract, side)
        val report: SuiteReport = run.report

        assertEquals(run.suite.cases.map { it.id }, report.result.outcomes.keys.toList())
        assertEquals(emptyMap<String, String>(), report.findings)
        assertEquals(report.result.outcomes.keys, report.casesWith(CaseOutcome.PASS))
        assertTrue(report.result.succeeded)
        assertEquals(emptyList<KnownGap>(), report.unknownGaps)
        assertTrue(run.server.closed, "the suite closes the database")
        assertEquals(emptyList<Path>(), PrivateMaterialFiles.process.paths())
        assertEquals(emptyList<Path>(), Files.list(run.workingDirectory).use { it.toList() })
    }

    @Test
    fun `the cases of a source come from the contract and the harness`() {
        val run = FakeRun(directory, PostgresTlsContract, Side.SOURCE)
        val byMode: Map<String, List<String>> =
            run.suite.cases.groupBy({ it.mode.mode }) { TlsConformanceResult.caseName(it.id) }
        val common =
            listOf("connects", "tls-required", "verify-chain", "verify-expired", "verify-host")
        val cloudRule = listOf("cloud-rule/check", "cloud-rule/discover", "cloud-rule/read")
        val observed = listOf("files", "secrets")

        assertEquals(PostgresTlsContract.modes.map { it.mode }, byMode.keys.toList())
        for (mode in listOf("disable", "allow", "prefer")) {
            assertEquals(common + cloudRule + observed, byMode[mode], mode)
        }
        assertEquals(common + cloudRule + "cloud-downgrade" + observed, byMode["require"])
        for (mode in listOf("verify-ca", "verify-full")) {
            assertEquals(
                common + "client-certificate" + cloudRule + "cloud-downgrade" + observed + "cdc",
                byMode[mode],
                mode,
            )
        }
        assertEquals(67, run.suite.cases.size)
        assertTrue(
            run.suite.cases.all {
                it.id == "${it.mode.mode}/${byMode.getValue(it.mode.mode)[0]}" || '/' in it.id
            },
        )
    }

    @Test
    fun `the cases of a destination have its operations and no change data capture`() {
        val run = FakeRun(directory, SqlServerTlsContract, Side.DESTINATION)
        val names: Set<String> =
            run.suite.cases.map { TlsConformanceResult.caseName(it.id) }.toSet()

        assertEquals(
            setOf(
                "connects",
                "tls-required",
                "verify-chain",
                "verify-expired",
                "verify-host",
                "cloud-rule/check",
                "cloud-rule/write",
                "cloud-downgrade",
                "files",
                "secrets",
            ),
            names,
        )
        // No mode of this contract takes a client certificate.
        assertEquals(3 * 9 + 2, run.suite.cases.size)
    }

    @Test
    fun `the server changes one setting at a time and ends closed`() {
        val run = FakeRun(directory, PostgresTlsContract)
        val report: SuiteReport = run.report

        assertEquals(
            listOf(
                "present(WRONG_HOST)",
                "present(EXPIRED)",
                "present(OTHER_CA)",
                "tls(REQUIRED)",
                "present(VALID)",
                "requireClientCertificate(true)",
                "tls(OFF)",
                "requireClientCertificate(false)",
            ),
            run.server.changes,
        )
        assertEquals(7, report.serverChanges)
        assertTrue(run.server.closed)
    }

    @Test
    fun `a setting that the server does not have skips its cases and changes nothing`() {
        val run =
            FakeRun(directory, PostgresTlsContract) {
                FakeTlsDatabase(it, withoutTls = false, clientCertificates = false)
            }
        val report: SuiteReport = run.report

        assertEquals(
            setOf(
                "require/tls-required",
                "verify-ca/tls-required",
                "verify-full/tls-required",
                "verify-ca/client-certificate",
                "verify-full/client-certificate",
            ),
            report.casesWith(CaseOutcome.SKIPPED),
        )
        assertEquals(
            "the fake server cannot run without TLS",
            report.findings["require/tls-required"],
        )
        assertEquals(
            "the fake server has no client certificates",
            report.findings["verify-full/client-certificate"],
        )
        assertEquals(emptySet<String>(), report.casesWith(CaseOutcome.FAIL))
        assertTrue(report.result.succeeded, "a skipped case does not fail the suite")
        assertEquals(
            listOf(
                "present(WRONG_HOST)",
                "present(EXPIRED)",
                "present(OTHER_CA)",
                "tls(REQUIRED)",
                "present(VALID)",
            ),
            run.server.changes,
        )
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("contractsAndDefects")
    fun `a defect of the connector fails exactly its cases`(contract: TlsContract, defect: Defect) {
        val run = FakeRun(directory, contract, defects = setOf(defect))
        val report: SuiteReport = run.report
        val expected: Set<String> = run.expectedFailures().of(defect)

        // Every defect has a case in the contract whose modes take every input.
        if (contract === PostgresTlsContract) assertTrue(expected.isNotEmpty(), "$defect")
        assertEquals(expected, report.casesWith(CaseOutcome.FAIL))
        assertEquals(
            report.result.outcomes.keys - expected,
            report.casesWith(CaseOutcome.PASS),
        )
        assertEquals(expected.isEmpty(), report.result.succeeded)
        assertEquals(expected, report.findings.keys)
    }

    @Test
    fun `without the Cloud rule on check the user parameter goes through too`() {
        val run =
            FakeRun(
                directory,
                PostgresTlsContract,
                defects = setOf(Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION),
                defectOperation = "check",
            )

        assertEquals(
            setOf(
                "disable/cloud-rule/check",
                "allow/cloud-rule/check",
                "prefer/cloud-rule/check",
                "require/cloud-downgrade",
                "verify-ca/cloud-downgrade",
                "verify-full/cloud-downgrade",
            ),
            run.report.casesWith(CaseOutcome.FAIL),
        )
        assertEquals(
            run.report.casesWith(CaseOutcome.FAIL),
            run.expectedFailures().of(Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION),
        )
    }

    @Test
    fun `the findings say what the connector did`() {
        fun findings(defect: Defect, caseId: String): String =
            FakeRun(
                    Files.createTempDirectory(directory, "run"),
                    PostgresTlsContract,
                    defects = setOf(defect),
                )
                .report
                .findings
                .getValue(caseId)

        assertEquals(
            "- check against a server that presents a certificate of an unknown authority: " +
                "expected a failure, but it succeeded",
            findings(Defect.SKIPS_CHAIN_VERIFICATION, "verify-ca/verify-chain"),
        )
        assertEquals(
            "- the server reports the session as not encrypted; the contract says encrypted " +
                "with a server that offers TLS",
            findings(Defect.CLAIMS_ENCRYPTION, "require/connects"),
        )
        assertTrue(
            findings(Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION, "disable/cloud-rule/read")
                .startsWith(
                    "- read on Airbyte Cloud, without an SSH tunnel: expected a configuration " +
                        "error that starts with the message of the Cloud rule, but it succeeded",
                ),
        )
        assertEquals(
            "- check on Airbyte Cloud with the parameter encrypt succeeded, and the server " +
                "reports the session as not encrypted",
            findings(Defect.LETS_DOWNGRADE_THROUGH, "verify-full/cloud-downgrade"),
        )
        assertEquals(
            "- a file was left in the working directory: ca-certificate-verify-ca.pem",
            findings(Defect.LEAVES_FILE_IN_WORKING_DIRECTORY, "verify-ca/files"),
        )
        assertEquals(
            "- the private file trusted-certificates-*.crt has the permissions rw-r--r--, " +
                "not rw-------\n" +
                "- the private file client-identity-*.p12 has the permissions rw-r--r--, " +
                "not rw-------",
            findings(Defect.WIDENS_FILE_PERMISSIONS, "verify-ca/files"),
        )
        assertEquals(
            "- the output of check contains a password that the toolkit generated",
            findings(Defect.PRINTS_GENERATED_PASSWORD, "verify-ca/secrets"),
        )
        assertEquals(
            "- the output of check contains a line of the client key",
            findings(Defect.PRINTS_CLIENT_KEY, "verify-full/secrets"),
        )
        assertEquals(
            listOf("check", "discover", "read").joinToString("\n") {
                "- the output of $it contains a value that secretsIn names\n" +
                    "- the output of $it on Airbyte Cloud contains a value that secretsIn names"
            },
            findings(Defect.PRINTS_DRIVER_PROPERTIES, "require/secrets"),
        )
    }

    @Test
    fun `a failing case that is a known gap is reported as a gap`() {
        val defect = Defect.SKIPS_HOST_NAME_CHECK
        val gap = KnownGap("verify-full/verify-host", "host name not verified yet", "issue/1")
        val run =
            FakeRun(directory, PostgresTlsContract, defects = setOf(defect), knownGaps = setOf(gap))
        val report: SuiteReport = run.report

        assertEquals(setOf(gap.caseId), report.casesWith(CaseOutcome.GAP))
        assertEquals(emptySet<String>(), report.casesWith(CaseOutcome.FAIL))
        assertTrue(report.result.succeeded, "a known gap does not fail the suite")
        assertEquals(listOf(gap), report.result.knownGaps)
        assertEquals(
            "Known gap: host name not verified yet (issue/1)\n" +
                "- check against a server that presents a certificate for another host name: " +
                "expected a failure, but it succeeded",
            report.findings[gap.caseId],
        )
        assertEquals(emptyList<KnownGap>(), report.unknownGaps)
    }

    @Test
    fun `a known gap that passes is stale and fails the suite`() {
        val gap = KnownGap("verify-full/verify-host", "host name not verified yet", "issue/1")
        val report: SuiteReport =
            FakeRun(directory, PostgresTlsContract, knownGaps = setOf(gap)).report

        assertEquals(setOf(gap.caseId), report.casesWith(CaseOutcome.STALE_GAP))
        assertFalse(report.result.succeeded)
        assertEquals(
            "The case passes, but it is declared as a known gap (host name not verified yet, " +
                "issue/1). Remove it from knownGaps.",
            report.findings[gap.caseId],
        )
    }

    @Test
    fun `a known gap of a skipped case stays a skipped case`() {
        val gap = KnownGap("require/tls-required", "not looked at", "issue/2")
        val report: SuiteReport =
            FakeRun(directory, PostgresTlsContract, knownGaps = setOf(gap)) {
                    FakeTlsDatabase(it, withoutTls = false)
                }
                .report

        assertEquals(CaseOutcome.SKIPPED, report.result.outcomes[gap.caseId])
        assertTrue(report.result.succeeded)
    }

    @Test
    fun `a known gap that names no case is reported`() {
        val unknown = KnownGap("verify-full/verify-hostname", "a typing error", "issue/3")
        val notForThisHarness = KnownGap("disable/cdc", "no such case for this mode", "issue/4")
        val report: SuiteReport =
            FakeRun(directory, PostgresTlsContract, knownGaps = setOf(unknown, notForThisHarness))
                .report

        assertEquals(setOf(unknown, notForThisHarness), report.unknownGaps.toSet())
    }

    @Test
    fun `the result is written, printed and read back`() {
        val gap = KnownGap("verify-full/verify-host", "host name not verified yet", "issue/1")
        val run =
            FakeRun(
                directory,
                SqlServerTlsContract,
                Side.DESTINATION,
                defects = setOf(Defect.SKIPS_HOST_NAME_CHECK, Defect.LETS_DOWNGRADE_THROUGH),
                knownGaps =
                    setOf(
                        KnownGap(
                            "encrypted_verify_certificate/verify-host",
                            "host name not verified yet",
                            "https://example.com/issues/1",
                        ),
                    ),
            ) {
                FakeTlsDatabase(it, withoutTls = false, clientCertificates = false)
            }
        val report: SuiteReport = run.report

        assertEquals(run.resultDirectory.resolve("mssql-destination.json"), report.file)
        assertEquals(report.result, TlsConformanceResult.read(report.file))
        assertEquals(
            """
            TLS conformance: mssql destination
            case              unencrypted  encrypted_trust_server_certificate  encrypted_verify_certificate
            connects          pass         pass                                pass
            tls-required      pass         skipped                             skipped
            verify-chain      pass         pass                                pass
            verify-expired    pass         pass                                pass
            verify-host       pass         pass                                gap
            cloud-rule/check  pass         pass                                pass
            cloud-rule/write  pass         pass                                pass
            cloud-downgrade   -            fail                                fail
            files             pass         pass                                pass
            secrets           pass         pass                                pass
            """
                .trimIndent(),
            report.result.matrix(),
        )
        val printed: String = run.printed.single()
        assertTrue(printed.startsWith(report.result.matrix()), printed)
        assertTrue(printed.contains("24 pass, 1 gap, 2 skipped, 2 fail; "), printed)
        assertTrue(printed.endsWith("Result file: ${report.file}"), printed)
        assertEquals(
            "host name not verified yet".let { "Known gap: $it (https://example.com/issues/1)" },
            report.result.details["encrypted_verify_certificate/verify-host"],
        )
        assertEquals(
            "the fake server cannot run without TLS",
            report.result.details["encrypted_verify_certificate/tls-required"],
        )
        assertFalse(gap.caseId in report.result.outcomes)
    }

    @Test
    fun `only the selected cases run`() {
        val selected = setOf("connects", "cloud-rule/check", "files")
        val run =
            FakeRun(
                directory,
                PostgresTlsContract,
                select = { TlsConformanceResult.caseName(it) in selected },
            )
        val report: SuiteReport = run.report

        assertEquals(
            selected,
            report.result.outcomes.keys.map { TlsConformanceResult.caseName(it) }.toSet(),
        )
        assertEquals(report.result.outcomes.keys, report.casesWith(CaseOutcome.PASS))
        // These cases need the server as it starts.
        assertEquals(emptyList<String>(), run.server.changes)
        assertEquals(0, report.serverChanges)
        // A gap of a case that exists but was not selected is not an unknown one.
        assertEquals(emptyList<KnownGap>(), report.unknownGaps)
    }

    @Test
    fun `an exception of the harness fails the case and not the run`() {
        val conforming = FakeRun(directory, SqlServerTlsContract)
        val harness =
            object : TlsConformanceHarness by conforming.harness {
                override fun run(operation: String, config: String, cloud: Boolean) =
                    if (operation == "discover") {
                        throw IllegalStateException("no catalog")
                    } else {
                        conforming.harness.run(operation, config, cloud)
                    }

                override fun query(config: String, sql: String, cloud: Boolean): String = "perhaps"
            }
        val report: SuiteReport =
            TlsConformanceSuite(
                    SqlServerTlsContract,
                    harness,
                    conforming.resultDirectory,
                    conforming.workingDirectory,
                    print = {},
                )
                .report

        assertEquals(
            "- the harness threw java.lang.IllegalStateException: no catalog",
            report.findings["unencrypted/cloud-rule/discover"],
        )
        assertEquals(
            "- the query for the state of the session returned neither true nor false",
            report.findings["unencrypted/connects"],
        )
        assertEquals(CaseOutcome.PASS, report.result.outcomes["unencrypted/cloud-rule/check"])
    }

    @Test
    fun `on Airbyte Cloud the suite does not connect to a loopback address`() {
        ServerSocket(0).use { listening ->
            val run =
                FakeRun(directory, SqlServerTlsContract) {
                    FakeTlsDatabase(it, host = "localhost", port = listening.localPort)
                }
            val report: SuiteReport = run.report
            val cloudCases: Set<String> =
                report.result.outcomes.keys.filter { "cloud-" in it }.toSet()

            if (LocalAddresses.nonLoopback().isEmpty()) {
                assertEquals(cloudCases, report.casesWith(CaseOutcome.SKIPPED))
                assertTrue(report.findings.values.all { "loopback address" in it })
            } else {
                assertEquals(report.result.outcomes.keys, report.casesWith(CaseOutcome.PASS))
                val hosts: Set<String> = run.dialect.hosts.toSet()
                assertTrue("localhost" in hosts, "outside Airbyte Cloud: $hosts")
                val other: String = (hosts - "localhost").single()
                assertTrue(other in LocalAddresses.nonLoopback(), other)
                assertFalse(CloudHostCheck.isLoopbackOrUnspecified(other))
            }
        }
    }

    @Test
    fun `the suite refuses a harness without check and a contract without modes`() {
        val run = FakeRun(directory, PostgresTlsContract)
        val withoutCheck =
            object : TlsConformanceHarness by run.harness {
                override val operations: List<String> = listOf("discover", "read")
            }
        val empty =
            object : TlsContract {
                override val database = "none"
                override val modes = emptyList<TlsModeContract>()
            }
        val twice =
            object : TlsContract {
                override val database = "twice"
                override val modes = PostgresTlsContract.modes + PostgresTlsContract.modes.first()
            }

        assertThrows(IllegalArgumentException::class.java) {
            TlsConformanceSuite(PostgresTlsContract, withoutCheck, run.resultDirectory)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TlsConformanceSuite(empty, run.harness, run.resultDirectory)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TlsConformanceSuite(twice, run.harness, run.resultDirectory)
        }
    }

    @Test
    fun `a database that does not start is not a result`() {
        val run = FakeRun(directory, PostgresTlsContract)
        val harness =
            object : TlsConformanceHarness by run.harness {
                override fun startDatabase(
                    authority: TestCertificateAuthority,
                ): TlsDatabaseFixture = throw IllegalStateException("no container runtime")
            }
        val suite =
            TlsConformanceSuite(PostgresTlsContract, harness, run.resultDirectory, print = {})

        assertThrows(IllegalStateException::class.java) { suite.report }
        assertFalse(Files.exists(run.resultDirectory))
    }

    companion object {
        @JvmStatic
        fun contractsAndSides(): Stream<Arguments> =
            listOf(PostgresTlsContract, SqlServerTlsContract)
                .flatMap { contract -> Side.entries.map { Arguments.of(contract, it) } }
                .stream()

        @JvmStatic
        fun contractsAndDefects(): Stream<Arguments> =
            listOf(PostgresTlsContract, SqlServerTlsContract)
                .flatMap { contract -> Defect.entries.map { Arguments.of(contract, it) } }
                .stream()
    }
}
