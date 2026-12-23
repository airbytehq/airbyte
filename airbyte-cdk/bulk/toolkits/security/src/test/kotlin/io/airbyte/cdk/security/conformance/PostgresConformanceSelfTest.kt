/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder

/**
 * The conformance suite of PostgreSQL, run the way a source runs it: against the miniature
 * connector, which builds its connections with the components of the toolkit and the PostgreSQL
 * JDBC driver. Every case passes, and no gap is declared.
 *
 * The test starts a container, so it has the tag `slow`.
 */
@Tag("slow")
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class PostgresSourceConformanceSelfTest :
    TlsConformanceTest(PostgresTlsContract, MiniatureHarnesses.postgres(Side.SOURCE)) {
    init {
        // The first instance is the one of the test factory, before the suite runs.
        SelfTestStart.of(javaClass)
    }

    @Test
    @Order(Int.MAX_VALUE)
    fun `no case was skipped and no gap is declared`() {
        SelfTestResult.assertConforms(
            "postgres",
            Side.SOURCE,
            SelfTestStart.of(javaClass),
            cases = 67,
        )
    }
}

/** The same for a destination: the operations check and write, without change data capture. */
@Tag("slow")
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class PostgresDestinationConformanceSelfTest :
    TlsConformanceTest(PostgresTlsContract, MiniatureHarnesses.postgres(Side.DESTINATION)) {
    init {
        // The first instance is the one of the test factory, before the suite runs.
        SelfTestStart.of(javaClass)
    }

    @Test
    @Order(Int.MAX_VALUE)
    fun `no case was skipped and no gap is declared`() {
        SelfTestResult.assertConforms(
            "postgres",
            Side.DESTINATION,
            SelfTestStart.of(javaClass),
            cases = 59,
        )
    }
}
