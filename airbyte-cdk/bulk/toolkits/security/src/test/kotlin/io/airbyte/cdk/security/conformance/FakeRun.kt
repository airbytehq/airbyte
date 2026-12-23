/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.FakeDialect
import io.airbyte.cdk.security.conformance.miniature.FakeTlsDatabase
import io.airbyte.cdk.security.conformance.miniature.MiniatureHarness
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import java.nio.file.Files
import java.nio.file.Path

/**
 * One run of the suite against the miniature connector and its in-memory database, with everything
 * a test reads afterwards. The working directory and the result directory are below [directory].
 */
internal class FakeRun(
    directory: Path,
    val contract: TlsContract,
    side: Side = Side.SOURCE,
    defects: Set<Defect> = emptySet(),
    knownGaps: Set<KnownGap> = emptySet(),
    select: (String) -> Boolean = { true },
    private val defectOperation: String = if (side == Side.SOURCE) "read" else "write",
    isolatesCdc: Boolean = true,
    /** The harness that the suite gets, made from the one of the miniature connector. */
    wrap: (MiniatureHarness) -> TlsConformanceHarness = { it },
    cloudHostRequired: Boolean = false,
    cloudHost: (TlsDatabaseFixture) -> TlsDatabaseFixture? = CloudHosts::view,
    private val database: (TestCertificateAuthority) -> FakeTlsDatabase = { FakeTlsDatabase(it) },
) {
    val dialect = FakeDialect(contract)
    val workingDirectory: Path = Files.createDirectories(directory.resolve("work"))
    val resultDirectory: Path = directory.resolve("result")
    val printed = mutableListOf<String>()

    /** The server of the run, once the suite started it. */
    lateinit var server: FakeTlsDatabase
        private set

    val harness: MiniatureHarness =
        MiniatureHarnesses.fake(
            fake = dialect,
            side = side,
            defects = defects,
            defectOperation = defectOperation,
            knownGaps = knownGaps,
            workingDirectory = workingDirectory,
            isolatesCdc = isolatesCdc,
            database = { authority -> database(authority).also { server = it } },
        )

    val suite =
        TlsConformanceSuite(
            contract = contract,
            harness = wrap(harness),
            resultDirectory = resultDirectory,
            workingDirectory = workingDirectory,
            select = select,
            print = { printed += it },
            cloudHostRequired = cloudHostRequired,
            cloudHost = cloudHost,
        )

    val report: SuiteReport
        get() = suite.report

    /** What must fail for one defect of the connector of this run, with a server like [server]. */
    fun expectedFailures(
        serverWithoutTls: Boolean = true,
        clientCertificates: Boolean = true,
    ): ExpectedFailures =
        ExpectedFailures(
            contract = contract,
            harness = harness,
            serverWithoutTls = serverWithoutTls,
            clientCertificates = clientCertificates,
            // The fake driver takes the client identity as a key store with a generated password.
            modesWithGeneratedPassword =
                contract.modes
                    .filter { it.takesClientCertificate && clientCertificates }
                    .map { it.mode }
                    .toSet(),
            defectOperation = defectOperation,
        )
}
