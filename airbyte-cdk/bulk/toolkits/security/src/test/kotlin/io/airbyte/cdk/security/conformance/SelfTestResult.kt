/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Reads the result file that a self-test of the suite wrote and checks what the dynamic tests do
 * not show: that no case was skipped without a reason of the server, and that no gap is declared.
 */
internal object SelfTestResult {
    /** How the reason starts with which the suite skips a case of Airbyte Cloud. */
    private const val NO_CLOUD_HOST = "the fixture is reached on a loopback address"

    /**
     * @param since when the test class started: the file is not older.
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
        // The suite removes the file of an earlier run when it starts, so a file that exists is
        // the one of this run. The time says the same, to the second: a file system can keep
        // the time of a file in whole seconds.
        val written: Instant = Files.getLastModifiedTime(file).toInstant()
        assertFalse(
            written.isBefore(since.truncatedTo(ChronoUnit.SECONDS)),
            "$file is the result of this run: written $written, started $since",
        )

        val result: TlsConformanceResult = TlsConformanceResult.read(file)
        assertEquals(database, result.database)
        assertEquals(side, result.side)
        assertEquals(emptyList<KnownGap>(), result.knownGaps)
        assertEquals(cases, result.outcomes.size)
        // Without an address other than loopback that reaches the fixture, the cases of
        // Airbyte Cloud cannot connect. The suite says for each case that it skipped for this
        // reason; it is all of them or none.
        val cloudCases: Set<String> = result.outcomes.keys.filter { "/cloud-" in it }.toSet()
        val withoutCloudHost: Set<String> =
            cloudCases.filter { result.details[it].orEmpty().startsWith(NO_CLOUD_HOST) }.toSet()
        assertTrue(
            withoutCloudHost.isEmpty() || withoutCloudHost == cloudCases,
            "$withoutCloudHost",
        )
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

/**
 * When each self-test class was first seen in this JVM. JUnit creates an instance of a test class
 * for each of its test methods, so a field of the instance would say when that instance was
 * created, which for the last method is after the suite wrote its file.
 */
internal object SelfTestStart {
    private val starts = ConcurrentHashMap<Class<*>, Instant>()

    /** Called from the constructor of a self-test: the first call for a class sets its time. */
    fun of(type: Class<*>): Instant = starts.computeIfAbsent(type) { Instant.now() }
}
