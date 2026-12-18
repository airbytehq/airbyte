/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Path
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.abort
import org.junit.jupiter.api.DynamicContainer.dynamicContainer
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.parallel.Isolated
import org.junit.jupiter.api.parallel.ResourceLock

/**
 * The TLS conformance suite of a connector. A connector test extends this class with the contract
 * of its database and its own [TlsConformanceHarness]; the source and the destination of a database
 * pass the same contract.
 *
 * The suite generates these cases for every mode of the contract. The id of a case is
 * `<mode>/<case>`, and each case is one dynamic test with that name.
 * - `connects`: with a server that offers TLS and presents a valid certificate, `check` succeeds,
 *   and the server reports the session as encrypted exactly when the contract says so.
 * - `tls-required`: a mode that always encrypts fails with a server without TLS. Another mode, with
 *   a server that refuses plain connections, fails or gets an encrypted session, as the contract
 *   says.
 * - `verify-chain`, `verify-expired`, `verify-host`: a mode that verifies the chain refuses a
 *   certificate of an unknown authority and an expired certificate; a mode that verifies the host
 *   name refuses a certificate for another name. A mode that does not verify connects.
 * - `client-certificate`, for a mode that takes one: a server that requires a client certificate
 *   accepts each client identity of the fixture (`TlsDatabaseFixture.clientIdentities`) with its
 *   key in each PEM form that exists for the algorithm of the key, with and without passphrase, and
 *   refuses a configuration without a client certificate.
 * - `cloud-rule/<operation>`, for every operation of the harness: on Airbyte Cloud, a mode that
 *   does not always encrypt ends with a configuration error that starts with
 *   `CloudConnectionPolicy.MESSAGE` or `MESSAGE_NO_TUNNEL`, and does not end that way when the
 *   configuration names an SSH tunnel; a mode that always encrypts succeeds. Outside Airbyte Cloud
 *   no operation ends with that message.
 * - `cloud-downgrade`, for a mode that always encrypts and a harness with a
 *   [TlsConformanceHarness.downgradeParameter]: on Airbyte Cloud, `check` with that parameter ends
 *   in one of three ways. It ends with the configuration error of the Cloud rule; or with another
 *   configuration error of the connector, for example because the connector does not take the
 *   parameter; or it succeeds and the server reports the session as encrypted. A `check` that fails
 *   with an error that is not a configuration error does not pass the case, and neither does a
 *   session that is not encrypted.
 * - `files`: the suite observes three places, after each call of the harness for the mode. The
 *   working directory of the test: no new file below it, without the directory `build` and the
 *   directories whose names start with a dot. The directories that
 *   [TlsConformanceHarness.watchedDirectories] names: no new file below them. The private directory
 *   of the toolkit: each file of `PrivateMaterialFiles.process` has mode 0600 in a directory of
 *   mode 0700, and after `close()` none exists. A file that the connector writes anywhere else, for
 *   example with its own code to the temporary directory of the machine, is not seen.
 * - `secrets`: nothing that a call of the harness for the mode printed contains a value of
 *   [TlsConformanceHarness.secretsIn], a line of the client key, its passphrase, or a password that
 *   the toolkit generated. What a call printed is the output of its [OperationResult] and what the
 *   JVM wrote to `System.out` and `System.err` during the call. The values of `secretsIn` and the
 *   passphrase are also looked for in the form that they have inside a JSON string.
 * - `cdc`, for a mode that verifies the chain and a harness with [TlsConformanceHarness.hasCdc]:
 *   with a server that refuses plain connections, `read` in the change data capture configuration
 *   succeeds, and the connection of change data capture alone ([TlsConformanceHarness.queryCdc])
 *   connects with an encrypted session; when that server presents a certificate of an unknown
 *   authority, the `read` fails and the connection of change data capture alone fails too. With a
 *   harness that cannot open that connection alone, the case is skipped.
 *
 * A case that needs a server setting the fixture does not have is skipped, with the reason of the
 * fixture. The cases of the Cloud rule connect to an address of the machine that is not a loopback
 * address, because a connector on Airbyte Cloud refuses a loopback host. On a machine that has no
 * such address they are skipped, and they fail when the environment variable `CI` is `true`.
 *
 * Known gaps: a case that fails and is listed in [TlsConformanceHarness.knownGaps] is reported as
 * skipped, with the reason and the tracking link of the gap, as long as each of its findings
 * contains the text that the gap names ([KnownGap.finding]). With another finding the case fails. A
 * listed case that passes fails, and so does a gap that names no case: the list can only shrink.
 *
 * The run starts with the first dynamic test, `suite/run`: it starts the database, runs the steps
 * of all cases grouped by server setting, so that a server which restarts for a change restarts as
 * rarely as possible, and stops the database. It prints the mode × case table and writes the result
 * to `<database>-<side>.json` in [resultDirectory]. [TlsParityMatrix] merges the files of a source
 * and a destination.
 *
 * The suite uses `PrivateMaterialFiles.process` and closes it after every call of the harness, and
 * it collects what the JVM writes to `System.out` and `System.err` during a call. Both belong to
 * the whole JVM, so the class is [Isolated]: no other test class runs in the same JVM at the same
 * time. A subclass is isolated too.
 */
@Isolated("closes PrivateMaterialFiles.process and collects System.out and System.err")
abstract class TlsConformanceTest(
    private val contract: TlsContract,
    private val harness: TlsConformanceHarness,
) {
    /**
     * The directory of the result file. The default is `build/tls-conformance` in the working
     * directory of the test, which is the directory of the connector in a Gradle build.
     */
    protected open val resultDirectory: Path
        get() = Path.of("build", "tls-conformance")

    @TestFactory
    @ResourceLock(PRIVATE_FILES_LOCK)
    fun tlsConformance(): Stream<DynamicNode> {
        val suite = TlsConformanceSuite(contract, harness, resultDirectory)
        // Kept as a result: a run that cannot start is not started again for each case.
        val run: Result<SuiteReport> by lazy { runCatching { suite.report } }
        val nodes = mutableListOf<DynamicNode>()
        nodes += dynamicTest(RUN) { run.getOrThrow() }
        for (mode in contract.modes) {
            val cases: List<ConformanceCase> = suite.cases.filter { it.mode == mode }
            if (cases.isEmpty()) continue
            nodes +=
                dynamicContainer(
                    mode.mode,
                    cases.map { case -> dynamicTest(case.id) { verdict(run, case.id) } },
                )
        }
        nodes += dynamicTest(KNOWN_GAPS) { knownGaps(run) }
        return nodes.stream()
    }

    private fun verdict(run: Result<SuiteReport>, caseId: String) {
        val report: SuiteReport = run.getOrElse { abort<Nothing>(NOT_RUN) }
        val findings: String = report.findings[caseId].orEmpty()
        when (report.result.outcomes.getValue(caseId)) {
            CaseOutcome.PASS -> Unit
            CaseOutcome.FAIL,
            CaseOutcome.STALE_GAP -> fail<Nothing>("$caseId\n$findings")
            CaseOutcome.GAP,
            CaseOutcome.SKIPPED -> abort<Nothing>(findings)
        }
    }

    private fun knownGaps(run: Result<SuiteReport>) {
        val report: SuiteReport = run.getOrElse { abort<Nothing>(NOT_RUN) }
        if (report.unknownGaps.isNotEmpty()) {
            fail<Nothing>(
                "These known gaps name no case of the suite. Remove them from knownGaps: " +
                    report.unknownGaps.joinToString(", ") { it.caseId },
            )
        }
    }

    companion object {
        /** The name of the dynamic test that runs the suite. */
        const val RUN: String = "suite/run"

        /** The name of the dynamic test that checks the list of known gaps. */
        const val KNOWN_GAPS: String = "suite/known-gaps"

        /** The JUnit resource lock of `PrivateMaterialFiles.process`. */
        const val PRIVATE_FILES_LOCK: String =
            "io.airbyte.cdk.security.material.PrivateMaterialFiles.process"

        private const val NOT_RUN = "the suite did not run: see $RUN"
    }
}
