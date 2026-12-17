/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.fixtures.LocalAddresses
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Reads the result file that a self-test of the suite wrote and checks what the dynamic tests do
 * not show: that no case was skipped without a reason of the server, and that no gap is declared.
 */
internal object SelfTestResult {
    /**
     * @param since the file must be newer: it is the one of this run.
     * @param cases how many cases the suite has for this connector.
     * @param skipped the cases that the server of the fixture cannot serve.
     */
    fun assertConforms(
        database: String,
        side: Side,
        since: Instant,
        cases: Int,
        skipped: Set<String> = emptySet(),
    ) {
        val file: Path =
            Path.of("build", "tls-conformance", TlsConformanceResult.fileName(database, side))
        assertTrue(Files.isRegularFile(file), "$file exists")
        val written: Instant = Files.getLastModifiedTime(file).toInstant()
        assertTrue(written.isAfter(since.minusSeconds(2)), "$file is the result of this run")

        val result: TlsConformanceResult = TlsConformanceResult.read(file)
        assertEquals(database, result.database)
        assertEquals(side, result.side)
        assertEquals(emptyList<KnownGap>(), result.knownGaps)
        assertEquals(cases, result.outcomes.size)
        // Without an address other than loopback, the cases of the Cloud rule cannot connect.
        val withoutCloudHost: Set<String> =
            if (LocalAddresses.nonLoopback().isEmpty()) {
                result.outcomes.keys.filter { "/cloud-" in it }.toSet()
            } else {
                emptySet()
            }
        val expectedSkipped: Set<String> = skipped + withoutCloudHost
        assertEquals(
            expectedSkipped,
            result.outcomes.filterValues { it == CaseOutcome.SKIPPED }.keys,
        )
        assertEquals(
            result.outcomes.keys - expectedSkipped,
            result.outcomes.filterValues { it == CaseOutcome.PASS }.keys,
        )
    }
}
