/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.conformance.miniature.Defect
import io.airbyte.cdk.security.conformance.miniature.FakeDialect
import io.airbyte.cdk.security.conformance.miniature.FakeTlsDatabase
import io.airbyte.cdk.security.conformance.miniature.MiniatureHarness
import io.airbyte.cdk.security.conformance.miniature.PostgresDialect
import io.airbyte.cdk.security.conformance.miniature.SqlServerDialect
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.fixtures.mssql.SqlServerTlsFixture
import io.airbyte.cdk.security.fixtures.postgres.PostgresTlsFixture
import java.nio.file.Path

/** The harnesses of the miniature connector for the two databases of the toolkit. */
internal object MiniatureHarnesses {
    fun postgres(
        side: Side,
        defects: Set<Defect> = emptySet(),
        defectOperation: String? = null,
        knownGaps: Set<KnownGap> = emptySet(),
        shared: TlsDatabaseFixture? = null,
        workingDirectory: Path = Path.of(""),
    ): MiniatureHarness =
        MiniatureHarness(
            dialect = PostgresDialect,
            side = side,
            start = { PostgresTlsFixture.start(it) },
            defects = defects,
            defectOperation = defectOperation,
            knownGaps = knownGaps,
            shared = shared,
            workingDirectory = workingDirectory,
        )

    fun sqlServer(
        side: Side,
        defects: Set<Defect> = emptySet(),
        defectOperation: String? = null,
        knownGaps: Set<KnownGap> = emptySet(),
        shared: TlsDatabaseFixture? = null,
        workingDirectory: Path = Path.of(""),
    ): MiniatureHarness =
        MiniatureHarness(
            dialect = SqlServerDialect,
            side = side,
            start = { startSqlServer(it) },
            defects = defects,
            defectOperation = defectOperation,
            knownGaps = knownGaps,
            shared = shared,
            workingDirectory = workingDirectory,
        )

    /**
     * The connector for the in-memory database of [fake], for any contract.
     *
     * @param database creates the server; the default one has every setting.
     */
    fun fake(
        fake: FakeDialect,
        side: Side,
        defects: Set<Defect> = emptySet(),
        defectOperation: String? = null,
        knownGaps: Set<KnownGap> = emptySet(),
        workingDirectory: Path = Path.of(""),
        isolatesCdc: Boolean = true,
        database: (TestCertificateAuthority) -> FakeTlsDatabase = { FakeTlsDatabase(it) },
    ): MiniatureHarness =
        MiniatureHarness(
            dialect = fake,
            side = side,
            start = { authority -> database(authority).also { fake.server = it } },
            defects = defects,
            defectOperation = defectOperation,
            knownGaps = knownGaps,
            workingDirectory = workingDirectory,
            isolatesCdc = isolatesCdc,
        )

    /** A SQL Server fixture that holds the [SqlServerSlot] until it is closed. */
    fun startSqlServer(authority: TestCertificateAuthority): TlsDatabaseFixture {
        val slot: AutoCloseable = SqlServerSlot.acquire()
        val fixture: SqlServerTlsFixture =
            try {
                SqlServerTlsFixture.start(authority)
            } catch (e: RuntimeException) {
                slot.close()
                throw e
            }
        return object : TlsDatabaseFixture by fixture {
            override fun close() {
                try {
                    fixture.close()
                } finally {
                    slot.close()
                }
            }
        }
    }
}
