/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.FakeTlsDatabase
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.host.CloudHostCheck
import io.airbyte.cdk.security.material.PrivateMaterialFiles
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import io.airbyte.cdk.util.Jsons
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
import org.junit.jupiter.api.parallel.Isolated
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
 *
 * The suite closes `PrivateMaterialFiles.process` and collects the standard output of the JVM, so
 * no other test class runs at the same time.
 */
@Isolated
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
        val gap =
            KnownGap(
                "verify-full/verify-host",
                "host name not verified yet",
                "issue/1",
                finding = HOST_NAME_FINDING,
            )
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
    fun `a known gap does not cover another finding of its case`() {
        // The gap was declared for one finding of the client certificate case. The connector
        // now fails the case in another way.
        val caseId = "verify-full/verify-host"
        val gap = KnownGap(caseId, "one key form", "issue/5", finding = "in the form PKCS1")
        val report: SuiteReport =
            FakeRun(
                    directory,
                    PostgresTlsContract,
                    defects = setOf(Defect.SKIPS_HOST_NAME_CHECK),
                    knownGaps = setOf(gap),
                )
                .report

        assertEquals(setOf(caseId), report.casesWith(CaseOutcome.FAIL))
        assertEquals(emptySet<String>(), report.casesWith(CaseOutcome.GAP))
        assertFalse(report.result.succeeded)
        assertEquals(
            "The case fails with a finding that its known gap does not name (the gap covers " +
                "\"in the form PKCS1\"):\n" +
                "- check against a server that presents a certificate for another host name: " +
                "expected a failure, but it succeeded",
            report.findings[caseId],
        )
    }

    @Test
    fun `a known gap covers a case only when it names each of its findings`() {
        // This connector leaves a file and widens the permissions of the private files: two
        // findings of the case `files`.
        val defects = setOf(Defect.LEAVES_FILE_IN_WORKING_DIRECTORY, Defect.WIDENS_FILE_PERMISSIONS)
        fun outcome(finding: String): CaseOutcome =
            FakeRun(
                    Files.createTempDirectory(directory, "run"),
                    PostgresTlsContract,
                    defects = defects,
                    knownGaps = setOf(KnownGap("verify-ca/files", "files", "issue/6", finding)),
                )
                .report
                .result
                .outcomes
                .getValue("verify-ca/files")

        assertEquals(CaseOutcome.FAIL, outcome("a file was left in the working directory"))
        assertEquals(CaseOutcome.FAIL, outcome("has the permissions rw-r--r--"))
        // A text that both findings have.
        assertEquals(CaseOutcome.GAP, outcome("file"))
        assertThrows(IllegalArgumentException::class.java) {
            KnownGap("verify-ca/files", "files", "issue/6", finding = " ")
        }
    }

    @Test
    fun `a known gap that passes is stale and fails the suite`() {
        val gap =
            KnownGap(
                "verify-full/verify-host",
                "host name not verified yet",
                "issue/1",
                finding = HOST_NAME_FINDING,
            )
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
        val gap = KnownGap("require/tls-required", "not looked at", "issue/2", "expected")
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
        val unknown = KnownGap("verify-full/verify-hostname", "a typing error", "issue/3", "x")
        val notForThisHarness =
            KnownGap("disable/cdc", "no such case for this mode", "issue/4", "x")
        val report: SuiteReport =
            FakeRun(directory, PostgresTlsContract, knownGaps = setOf(unknown, notForThisHarness))
                .report

        assertEquals(setOf(unknown, notForThisHarness), report.unknownGaps.toSet())
    }

    @Test
    fun `the result is written, printed and read back`() {
        val gap =
            KnownGap(
                "verify-full/verify-host",
                "host name not verified yet",
                "issue/1",
                finding = HOST_NAME_FINDING,
            )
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
                            finding = HOST_NAME_FINDING,
                        ),
                    ),
            ) {
                FakeTlsDatabase(it, withoutTls = false, clientCertificates = false)
            }
        val report: SuiteReport = run.report

        assertEquals(run.resultDirectory.resolve("mssql-destination.json"), report.file)
        assertEquals(report.result, TlsConformanceResult.read(report.file))
        assertEquals(SqlServerTlsContract.modes, report.result.contract)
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

            // The host that the suite itself finds for this fixture, on this machine.
            val cloudHost: String? = CloudHosts.hostFor(run.server)
            if (cloudHost == null) {
                assertEquals(cloudCases, report.casesWith(CaseOutcome.SKIPPED))
                assertTrue(report.findings.values.all { "loopback address" in it })
            } else {
                assertEquals(report.result.outcomes.keys, report.casesWith(CaseOutcome.PASS))
                val hosts: Set<String> = run.dialect.hosts.toSet()
                assertTrue("localhost" in hosts, "outside Airbyte Cloud: $hosts")
                assertEquals(setOf("localhost", cloudHost), hosts)
                assertFalse(CloudHostCheck.isLoopbackOrUnspecified(cloudHost))
            }
        }
    }

    @Test
    fun `without a host for Airbyte Cloud its cases are skipped, and fail where they must run`() {
        fun run(required: Boolean): SuiteReport =
            FakeRun(
                    Files.createTempDirectory(directory, "run"),
                    SqlServerTlsContract,
                    cloudHostRequired = required,
                    cloudHost = { null },
                )
                .report
        val reason =
            "the fixture is reached on a loopback address, which a connector refuses on " +
                "Airbyte Cloud, and this machine has no other address that reaches the fixture"

        val skipped: SuiteReport = run(required = false)
        val cloudCases: Set<String> = skipped.result.outcomes.keys.filter { "cloud-" in it }.toSet()
        assertEquals(3 * 3 + 2, cloudCases.size)
        assertEquals(cloudCases, skipped.casesWith(CaseOutcome.SKIPPED))
        assertEquals(skipped.result.outcomes.keys - cloudCases, skipped.casesWith(CaseOutcome.PASS))
        assertEquals(setOf(reason), cloudCases.map { skipped.findings.getValue(it) }.toSet())
        assertTrue(skipped.result.succeeded)

        val failed: SuiteReport = run(required = true)
        assertEquals(cloudCases, failed.casesWith(CaseOutcome.FAIL))
        assertEquals(failed.result.outcomes.keys - cloudCases, failed.casesWith(CaseOutcome.PASS))
        assertEquals(
            setOf(
                "- $reason. With the environment variable CI=true the cases of Airbyte Cloud " +
                    "must run: this is a failure",
            ),
            cloudCases.map { failed.findings.getValue(it) }.toSet(),
        )
        assertFalse(failed.result.succeeded)
    }

    @Test
    fun `a harness that cannot open the connection of change data capture alone skips the case`() {
        val cdcCases = setOf("verify-ca/cdc", "verify-full/cdc")
        val reason =
            "the harness does not open the connection of change data capture alone " +
                "(TlsConformanceHarness.queryCdc), so the suite cannot tell whether that " +
                "connection verifies the server"
        // With and without the defect that the case exists for: a read cannot show it, because
        // the main connection of the read verifies the server.
        for (defects in listOf(emptySet(), setOf(Defect.CDC_SKIPS_VERIFICATION))) {
            val report: SuiteReport =
                FakeRun(
                        Files.createTempDirectory(directory, "run"),
                        PostgresTlsContract,
                        defects = defects,
                        isolatesCdc = false,
                    )
                    .report

            assertEquals(cdcCases, report.casesWith(CaseOutcome.SKIPPED), "$defects")
            assertEquals(
                report.result.outcomes.keys - cdcCases,
                report.casesWith(CaseOutcome.PASS),
            )
            assertEquals(setOf(reason), cdcCases.map { report.findings.getValue(it) }.toSet())
        }

        // The default of the interface is such a harness.
        val run = FakeRun(Files.createTempDirectory(directory, "run"), PostgresTlsContract)
        val plain =
            object : TlsConformanceHarness {
                override val side = run.harness.side
                override val operations = run.harness.operations
                override val downgradeParameter = run.harness.downgradeParameter
                override val hasCdc = true
                override val knownGaps = emptySet<KnownGap>()

                override fun startDatabase(authority: TestCertificateAuthority) =
                    run.harness.startDatabase(authority)

                override fun config(mode: String, fixture: TlsDatabaseFixture, inputs: TlsInputs) =
                    run.harness.config(mode, fixture, inputs)

                override fun run(operation: String, config: String, cloud: Boolean) =
                    run.harness.run(operation, config, cloud)

                override fun query(config: String, sql: String, cloud: Boolean) =
                    run.harness.query(config, sql, cloud)

                override fun secretsIn(config: String) = run.harness.secretsIn(config)
            }
        val report: SuiteReport =
            TlsConformanceSuite(
                    PostgresTlsContract,
                    plain,
                    run.resultDirectory,
                    run.workingDirectory,
                    print = {},
                )
                .report
        assertEquals(cdcCases, report.casesWith(CaseOutcome.SKIPPED))
        assertEquals(emptyList<Path>(), plain.watchedDirectories)
    }

    @Test
    fun `the findings of the change data capture case name the connection`() {
        val report: SuiteReport =
            FakeRun(
                    directory,
                    PostgresTlsContract,
                    defects = setOf(Defect.CDC_SKIPS_VERIFICATION),
                )
                .report
        assertEquals(
            "- the connection of change data capture alone, against a server that presents a " +
                "certificate of an unknown authority: expected a failure, but it connected",
            report.findings["verify-full/cdc"],
        )
    }

    @Test
    fun `a file in a directory that the harness names is a finding of the files case`() {
        val extra: Path = Files.createDirectories(directory.resolve("connector-temporary"))
        Files.writeString(extra.resolve("was-there-before"), "x")
        fun run(watched: List<Path>): SuiteReport =
            FakeRun(
                    Files.createTempDirectory(directory, "run"),
                    SqlServerTlsContract,
                    wrap = { harness ->
                        object : TlsConformanceHarness by harness {
                            override val watchedDirectories: List<Path> = watched

                            override fun run(operation: String, config: String, cloud: Boolean) =
                                harness.run(operation, config, cloud).also {
                                    // A connector that writes a file with its own code.
                                    Files.writeString(extra.resolve("leaked-key.pem"), "not a key")
                                }
                        }
                    },
                )
                .report

        // The suite does not look at a directory that nobody names.
        val unseen: SuiteReport = run(watched = emptyList())
        assertEquals(unseen.result.outcomes.keys, unseen.casesWith(CaseOutcome.PASS))
        Files.delete(extra.resolve("leaked-key.pem"))

        val seen: SuiteReport = run(watched = listOf(extra))
        val filesCases: Set<String> = SqlServerTlsContract.modes.map { "${it.mode}/files" }.toSet()
        assertEquals(filesCases, seen.casesWith(CaseOutcome.FAIL))
        assertEquals(
            setOf("- a file was left in the directory $extra: leaked-key.pem"),
            filesCases.map { seen.findings.getValue(it) }.toSet(),
        )
    }

    @Test
    fun `a secret is found in the forms that an output gives it`() {
        val twoLines = "first line of a secret\nsecond line of a secret"
        val withQuote = "pa\"ss\\word-with-a-quote"
        val nonAscii = "pässwörd-with-ümlauts"
        val before = System.out to System.err

        /** A connector that prints [text] with [print] during each operation. */
        fun secretsOutcomes(text: String, print: (String) -> String): Set<CaseOutcome> =
            FakeRun(
                    Files.createTempDirectory(directory, "run"),
                    SqlServerTlsContract,
                    select = { TlsConformanceResult.caseName(it) in setOf("connects", "secrets") },
                    wrap = { harness ->
                        object : TlsConformanceHarness by harness {
                            override fun secretsIn(config: String): List<String> =
                                harness.secretsIn(config) + listOf(twoLines, withQuote, nonAscii)

                            override fun run(operation: String, config: String, cloud: Boolean) =
                                harness.run(operation, config, cloud).let {
                                    it.copy(output = it.output + print(text))
                                }
                        }
                    },
                )
                .report
                .result
                .outcomes
                .filterKeys { it.endsWith("/secrets") }
                .values
                .toSet()

        fun json(value: String): String = Jsons.writeValueAsString(mapOf("message" to value))
        val failed = setOf(CaseOutcome.FAIL)
        for (secret in listOf(twoLines, withQuote, nonAscii)) {
            assertEquals(failed, secretsOutcomes(secret) { it }, "as it is")
            assertEquals(failed, secretsOutcomes(secret) { json(it) }, "in a JSON line")
            assertEquals(failed, secretsOutcomes(secret) { json(json(it)) }, "in JSON in JSON")
        }
        assertEquals(
            failed,
            secretsOutcomes(nonAscii) { "\"${SecretForms.jsonEscaped(it, asciiOnly = true)}\"" },
        )
        // One line of the secret with two, with other text around it.
        assertEquals(failed, secretsOutcomes("first line of a secret") { "DEBUG key: $it ..." })
        // The control: an output without a secret.
        assertEquals(setOf(CaseOutcome.PASS), secretsOutcomes("nothing secret") { json(it) })

        // What a connector writes to the standard streams is part of what it printed.
        for (stream in listOf("out", "err")) {
            val outcomes: Set<CaseOutcome> =
                secretsOutcomes(withQuote) {
                    (if (stream == "out") System.out else System.err).println("leaked: $it")
                    ""
                }
            assertEquals(failed, outcomes, "System.$stream")
        }
        assertEquals(before, System.out to System.err, "the streams of the JVM are put back")
    }

    @Test
    fun `the user parameter case passes when the connector refuses or ignores the parameter`() {
        // The connector that conforms refuses the parameter with the Cloud rule.
        val conforming = FakeRun(Files.createTempDirectory(directory, "run"), SqlServerTlsContract)
        assertEquals(DOWNGRADE_CASES, downgrade(conforming.report, CaseOutcome.PASS))
        val withParameter: String =
            conforming.harness.config(
                "encrypted_verify_certificate",
                conforming.server,
                TlsInputs(
                    caCertificatePem = conforming.server.trustedCaPem,
                    extraParameters = mapOf(conforming.harness.downgradeParameter),
                ),
            )
        val refused: OperationResult = conforming.harness.run("check", withParameter, cloud = true)
        assertTrue(refused.configErrorMessage.orEmpty().startsWith(CloudConnectionPolicy.MESSAGE))

        // A connector that does not take the parameter: a configuration error of its own.
        val notAllowed: SuiteReport =
            downgradeRun(
                check = { _, _ ->
                    OperationResult(
                        succeeded = false,
                        configErrorMessage = "The parameter encrypt is not allowed.",
                        output = "",
                    )
                },
            )
        assertEquals(DOWNGRADE_CASES, downgrade(notAllowed, CaseOutcome.PASS))
        assertEquals(notAllowed.result.outcomes.keys, notAllowed.casesWith(CaseOutcome.PASS))

        // A connector that ignores the parameter: the check succeeds and the session is encrypted.
        val ignored: SuiteReport =
            downgradeRun(
                check = { harness, config ->
                    harness.run("check", withoutParameters(config), true)
                },
                query = { harness, config, sql ->
                    harness.query(withoutParameters(config), sql, true)
                },
            )
        assertEquals(DOWNGRADE_CASES, downgrade(ignored, CaseOutcome.PASS))
        assertEquals(ignored.result.outcomes.keys, ignored.casesWith(CaseOutcome.PASS))
    }

    @Test
    fun `the user parameter case fails for another failure and for a session without encryption`() {
        val what = "- check on Airbyte Cloud with the parameter encrypt"

        // A check that fails with an error that is not a configuration error.
        val otherFailure: SuiteReport =
            downgradeRun(
                check = { _, _ ->
                    OperationResult(succeeded = false, configErrorMessage = null, output = "")
                },
            )
        assertEquals(DOWNGRADE_CASES, otherFailure.casesWith(CaseOutcome.FAIL))
        assertEquals(
            setOf(
                "$what: expected a configuration error, or a session that the server reports " +
                    "as encrypted, but it failed with an error that is not a configuration error",
            ),
            DOWNGRADE_CASES.map { otherFailure.findings.getValue(it) }.toSet(),
        )

        // A check that succeeds, with a session that the server reports as not encrypted.
        val plainSession: SuiteReport =
            downgradeRun(
                check = { harness, config ->
                    harness.run("check", withoutParameters(config), true)
                },
                query = { _, _, _ -> "false" },
            )
        assertEquals(DOWNGRADE_CASES, plainSession.casesWith(CaseOutcome.FAIL))
        assertEquals(
            setOf("$what succeeded, and the server reports the session as not encrypted"),
            DOWNGRADE_CASES.map { plainSession.findings.getValue(it) }.toSet(),
        )

        // A check that succeeds, with a session that the server cannot confirm.
        val noSession: SuiteReport =
            downgradeRun(
                check = { harness, config ->
                    harness.run("check", withoutParameters(config), true)
                },
                query = { _, _, _ -> throw IllegalStateException("no session") },
            )
        assertEquals(DOWNGRADE_CASES, noSession.casesWith(CaseOutcome.FAIL))
        assertEquals(
            setOf(
                "- the query for the state of the session threw " +
                    "java.lang.IllegalStateException: no session",
            ),
            DOWNGRADE_CASES.map { noSession.findings.getValue(it) }.toSet(),
        )
        // The connector whose Cloud rule does not see the parameter is one of the defects of
        // `a defect of the connector fails exactly its cases`.
    }

    /**
     * A run with a connector that answers a `check` on Airbyte Cloud with the user parameter as
     * [check] says, and the query for the state of that session as [query] says.
     */
    private fun downgradeRun(
        check: (harness: TlsConformanceHarness, config: String) -> OperationResult,
        query: (harness: TlsConformanceHarness, config: String, sql: String) -> String =
            { harness, config, sql ->
                harness.query(config, sql, true)
            },
    ): SuiteReport =
        FakeRun(
                Files.createTempDirectory(directory, "run"),
                SqlServerTlsContract,
                wrap = { harness ->
                    object : TlsConformanceHarness by harness {
                        override fun run(operation: String, config: String, cloud: Boolean) =
                            if (cloud && USER_PARAMETERS in config) {
                                check(harness, config)
                            } else {
                                harness.run(operation, config, cloud)
                            }

                        override fun query(config: String, sql: String, cloud: Boolean) =
                            if (cloud && USER_PARAMETERS in config) {
                                query(harness, config, sql)
                            } else {
                                harness.query(config, sql, cloud)
                            }
                    }
                },
            )
            .report

    private fun downgrade(report: SuiteReport, outcome: CaseOutcome): Set<String> =
        report.casesWith(outcome).filter { it.endsWith("/cloud-downgrade") }.toSet()

    /** [config] without the setting for the parameters of the user. */
    private fun withoutParameters(config: String): String =
        Jsons.writeValueAsString(
            (Jsons.readTree(config) as ObjectNode).also { it.remove(USER_PARAMETERS) },
        )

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

    @Test
    fun `a run that ends early leaves no result file of an earlier run`() {
        val earlier = FakeRun(directory, PostgresTlsContract)
        val file: Path = earlier.report.file
        assertTrue(Files.isRegularFile(file))

        val harness =
            object : TlsConformanceHarness by earlier.harness {
                override fun startDatabase(
                    authority: TestCertificateAuthority,
                ): TlsDatabaseFixture = throw IllegalStateException("no container runtime")
            }
        val suite =
            TlsConformanceSuite(PostgresTlsContract, harness, earlier.resultDirectory, print = {})
        assertThrows(IllegalStateException::class.java) { suite.report }
        assertFalse(Files.exists(file), "the file of the earlier run is gone")
    }

    companion object {
        private const val HOST_NAME_FINDING = "a certificate for another host name"
        private const val USER_PARAMETERS = "jdbc_url_params"
        private val DOWNGRADE_CASES =
            setOf(
                "encrypted_trust_server_certificate/cloud-downgrade",
                "encrypted_verify_certificate/cloud-downgrade",
            )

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
