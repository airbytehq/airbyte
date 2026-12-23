/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder

/**
 * The conformance suite of SQL Server, run the way a source runs it: against the miniature
 * connector, which builds its connections with the components of the toolkit and the Microsoft JDBC
 * driver. Every case that the server can serve passes, and no gap is declared.
 *
 * A SQL Server cannot run without TLS, so the case that needs such a server is skipped for the two
 * modes that always encrypt. No mode takes a client certificate.
 *
 * The test starts a container, so it has the tag `slow`.
 */
@Tag("slow")
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class SqlServerConformanceSelfTest :
    TlsConformanceTest(SqlServerTlsContract, MiniatureHarnesses.sqlServer(Side.SOURCE)) {
    init {
        // The first instance is the one of the test factory, before the suite runs.
        SelfTestStart.of(javaClass)
    }

    @Test
    @Order(Int.MAX_VALUE)
    fun `only what the server cannot serve was skipped, and no gap is declared`() {
        SelfTestResult.assertConforms(
            "mssql",
            Side.SOURCE,
            SelfTestStart.of(javaClass),
            cases = 33,
            skipped =
                setOf(
                    "${SqlServerTlsContract.ENCRYPTED_TRUST_SERVER_CERTIFICATE}/tls-required",
                    "${SqlServerTlsContract.ENCRYPTED_VERIFY_CERTIFICATE}/tls-required",
                ),
        )
    }
}
