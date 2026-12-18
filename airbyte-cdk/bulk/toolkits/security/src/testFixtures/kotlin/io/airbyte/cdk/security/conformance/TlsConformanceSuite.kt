/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.material.GeneratedSecret
import io.airbyte.cdk.security.material.PrivateMaterialFiles
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Generates the cases from a contract and runs them against the harness of a connector.
 *
 * A case consists of steps, and each step needs the server in one state: a certificate, a TLS mode,
 * client certificates required or not. The steps of all cases run grouped by that state, in an
 * order in which one setting changes at a time, because a server may have to restart for each
 * change. A case is therefore complete only when the run is.
 *
 * The cases `files` and `secrets` have no step: the suite looks at the working directory, at the
 * directories that the harness names, at the private files of the toolkit and at the output after
 * every call of the harness, and counts what it finds for the mode of that call.
 */
internal class TlsConformanceSuite(
    private val contract: TlsContract,
    private val harness: TlsConformanceHarness,
    private val resultDirectory: Path,
    private val workingDirectory: Path = Path.of("").toAbsolutePath(),
    /** Which cases run. The others are not part of the result. */
    private val select: (caseId: String) -> Boolean = { true },
    private val print: (String) -> Unit = ::println,
    /**
     * True when a case of Airbyte Cloud fails, and is not skipped, on a machine without an address
     * that such a case can connect to. The default is true where the environment variable `CI` is
     * `true`.
     */
    private val cloudHostRequired: Boolean = System.getenv(CI_VARIABLE) == "true",
    /** The fixture under a host that Airbyte Cloud accepts, or null when there is none. */
    private val cloudHost: (TlsDatabaseFixture) -> TlsDatabaseFixture? = CloudHosts::view,
) {
    private val steps = mutableListOf<Step>()
    private val allCaseIds = mutableListOf<String>()

    /** The passphrase of the encrypted client keys of this run. */
    private val passphrase = "Passphrase-${UUID.randomUUID()}"

    /** The cases that run, in the order of the result: by mode, then by case. */
    val cases: List<ConformanceCase>

    /** Runs the suite on first use. */
    val report: SuiteReport by lazy { execute() }

    init {
        require(contract.modes.isNotEmpty()) { "The contract has no mode" }
        require(contract.modes.map { it.mode }.distinct().size == contract.modes.size) {
            "The contract names a mode twice"
        }
        require(TlsConformanceHarness.CHECK in harness.operations) {
            "The operations of the harness must contain '${TlsConformanceHarness.CHECK}'"
        }
        cases = contract.modes.flatMap { plan(it) }
    }

    private fun plan(mode: TlsModeContract): List<ConformanceCase> {
        val planned = mutableListOf<ConformanceCase>()

        /** Adds a case, unless it is not selected. [stepsOf] lists the steps of the case. */
        fun case(name: String, stepsOf: (ConformanceCase) -> List<Step> = { emptyList() }) {
            val id: String = ConformanceCases.id(mode.mode, name)
            allCaseIds += id
            if (!select(id)) return
            val case = ConformanceCase(id, mode)
            planned += case
            steps += stepsOf(case)
        }

        case(ConformanceCases.CONNECTS) {
            listOf(Step(it, ServerState.OFFERED) { c -> connects(c) })
        }
        case(ConformanceCases.TLS_REQUIRED) {
            if (mode.encrypts) {
                listOf(Step(it, ServerState.WITHOUT_TLS) { c -> refusesServerWithoutTls(c) })
            } else {
                listOf(Step(it, ServerState.REQUIRED) { c -> meetsServerThatRequiresTls(c) })
            }
        }
        case(ConformanceCases.VERIFY_CHAIN) {
            val state = ServerState(ServerCertificate.OTHER_CA, ServerTls.OFFERED)
            listOf(
                Step(it, state) { c ->
                    verifies(c, mode.verifiesChain, "a certificate of an unknown authority")
                },
            )
        }
        case(ConformanceCases.VERIFY_EXPIRED) {
            val state = ServerState(ServerCertificate.EXPIRED, ServerTls.OFFERED)
            listOf(
                Step(it, state) { c -> verifies(c, mode.verifiesChain, "an expired certificate") },
            )
        }
        case(ConformanceCases.VERIFY_HOST) {
            val state = ServerState(ServerCertificate.WRONG_HOST, ServerTls.OFFERED)
            listOf(
                Step(it, state) { c ->
                    verifies(c, mode.verifiesHostName, "a certificate for another host name")
                },
            )
        }
        if (mode.takesClientCertificate) {
            case(ConformanceCases.CLIENT_CERTIFICATE) {
                listOf(
                    Step(it, ServerState.CLIENT_CERTIFICATE_REQUIRED) { c -> clientCertificate(c) },
                )
            }
        }
        for (operation in harness.operations) {
            case(ConformanceCases.cloudRule(operation)) {
                listOf(Step(it, ServerState.OFFERED) { c -> cloudRule(c, operation) })
            }
        }
        if (mode.encrypts && harness.downgradeParameter != null) {
            case(ConformanceCases.CLOUD_DOWNGRADE) {
                listOf(Step(it, ServerState.OFFERED) { c -> cloudDowngrade(c) })
            }
        }
        case(ConformanceCases.FILES)
        case(ConformanceCases.SECRETS)
        if (harness.hasCdc && mode.verifiesChain) {
            case(ConformanceCases.CDC) {
                val unknownAuthority = ServerState(ServerCertificate.OTHER_CA, ServerTls.REQUIRED)
                listOf(
                    Step(it, unknownAuthority) { c -> cdc(c, expectSuccess = false) },
                    Step(it, ServerState.REQUIRED) { c -> cdc(c, expectSuccess = true) },
                )
            }
        }
        return planned
    }

    private fun execute(): SuiteReport {
        val started: Long = System.nanoTime()
        // The file of an earlier run is not the result of this one, also when this run ends
        // before it writes its own.
        Files.deleteIfExists(
            resultDirectory.resolve(TlsConformanceResult.fileName(contract.database, harness.side)),
        )
        val authority = TestCertificateAuthority("TLS conformance CA")
        val fixture: TlsDatabaseFixture = harness.startDatabase(authority)
        val execution: SuiteExecution =
            try {
                // A file of an earlier test is not a finding of this run, and a password that was
                // generated before the recording starts would not be in it.
                PrivateMaterialFiles.process.close()
                GeneratedSecret.record().use { recording ->
                    SuiteExecution(
                            harness,
                            fixture,
                            recording,
                            workingDirectory,
                            passphrase,
                            cloudHostRequired,
                            cloudHost,
                        )
                        .also { it.run(steps) }
                }
            } finally {
                fixture.close()
            }
        for (case in cases) {
            val name: String = TlsConformanceResult.caseName(case.id)
            val observed: Map<String, List<String>>? =
                when (name) {
                    ConformanceCases.FILES -> execution.fileFindings
                    ConformanceCases.SECRETS -> execution.secretFindings
                    else -> null
                }
            if (observed != null && case.mode.mode in execution.observedModes) {
                case.ran = true
                case.failures += observed[case.mode.mode].orEmpty().distinct()
            }
        }
        val millis: Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        return report(execution, millis)
    }

    private fun report(execution: SuiteExecution, millis: Long): SuiteReport {
        val gaps: Map<String, KnownGap> = harness.knownGaps.associateBy { it.caseId }
        val outcomes = LinkedHashMap<String, CaseOutcome>()
        val findings = LinkedHashMap<String, String>()
        for (case in cases) {
            val gap: KnownGap? = gaps[case.id]
            // A gap covers the finding that it names. Another finding of the same case is a
            // failure of the case.
            val notCovered: List<String> =
                if (gap == null) case.failures else case.failures.filter { gap.finding !in it }
            val outcome: CaseOutcome =
                when {
                    case.failures.isNotEmpty() && notCovered.isEmpty() -> CaseOutcome.GAP
                    case.failures.isNotEmpty() -> CaseOutcome.FAIL
                    case.skips.isNotEmpty() || !case.ran -> CaseOutcome.SKIPPED
                    gap != null -> CaseOutcome.STALE_GAP
                    else -> CaseOutcome.PASS
                }
            outcomes[case.id] = outcome
            val text: String? =
                when (outcome) {
                    CaseOutcome.PASS -> null
                    CaseOutcome.FAIL ->
                        if (gap == null) {
                            bullets(case.failures)
                        } else {
                            "The case fails with a finding that its known gap does not name " +
                                "(the gap covers \"${gap.finding}\"):\n${bullets(notCovered)}"
                        }
                    CaseOutcome.GAP ->
                        "Known gap: ${gap!!.reason} (${gap.trackingUrl})\n${bullets(case.failures)}"
                    CaseOutcome.SKIPPED ->
                        case.skips.distinct().joinToString("; ").ifEmpty {
                            "no operation of this mode ran"
                        }
                    CaseOutcome.STALE_GAP ->
                        "The case passes, but it is declared as a known gap " +
                            "(${gap!!.reason}, ${gap.trackingUrl}). Remove it from knownGaps."
                }
            if (text != null) findings[case.id] = text
        }
        val result =
            TlsConformanceResult(
                database = contract.database,
                side = harness.side,
                contract = contract.modes,
                outcomes = outcomes,
                knownGaps = harness.knownGaps.sortedBy { it.caseId },
                details = findings.mapValues { (_, text) -> firstLine(text) },
            )
        val file: Path = result.write(resultDirectory)
        val counts: String =
            CaseOutcome.entries
                .map { outcome -> outcomes.values.count { it == outcome } to outcome.text }
                .filter { it.first > 0 }
                .joinToString(", ") { "${it.first} ${it.second}" }
        print(
            "${result.matrix()}\n" +
                "$counts; ${execution.harnessCalls} calls of the harness, " +
                "${execution.serverChanges} changes of the server setting, $millis ms\n" +
                "Result file: $file",
        )
        return SuiteReport(
            result = result,
            findings = findings,
            unknownGaps = harness.knownGaps.filter { it.caseId !in allCaseIds },
            file = file,
            serverChanges = execution.serverChanges,
            harnessCalls = execution.harnessCalls,
            millis = millis,
        )
    }

    private companion object {
        const val MAXIMUM_DETAIL = 300
        const val CI_VARIABLE = "CI"

        fun bullets(lines: List<String>): String = lines.joinToString("\n") { "- $it" }

        fun firstLine(text: String): String =
            text.lineSequence().first().removePrefix("- ").take(MAXIMUM_DETAIL)
    }
}
