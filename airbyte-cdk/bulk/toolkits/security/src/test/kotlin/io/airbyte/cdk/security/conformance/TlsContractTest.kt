/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.conformance.contracts.PostgresTlsContract
import io.airbyte.cdk.security.conformance.contracts.SqlServerTlsContract
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The two contracts that the toolkit ships, as tables. */
class TlsContractTest {
    @Test
    fun `the contract of PostgreSQL`() {
        assertEquals("postgres", PostgresTlsContract.database)
        assertEquals(
            listOf(
                "mode        | always | offered | required | chain | host | CA  | client",
                "disable     | no     | no      | no       | no    | no   | no  | no",
                "allow       | no     | no      | yes      | no    | no   | no  | no",
                "prefer      | no     | yes     | yes      | no    | no   | no  | no",
                "require     | yes    | yes     | yes      | no    | no   | no  | no",
                "verify-ca   | yes    | yes     | yes      | yes   | no   | yes | yes",
                "verify-full | yes    | yes     | yes      | yes   | yes  | yes | yes",
            ),
            table(PostgresTlsContract),
        )
    }

    @Test
    fun `the contract of SQL Server`() {
        assertEquals("mssql", SqlServerTlsContract.database)
        assertEquals(
            listOf(
                "mode                               | always | offered | required | chain | host | CA  | client",
                "unencrypted                        | no     | no      | yes      | no    | no   | no  | no",
                "encrypted_trust_server_certificate | yes    | yes     | yes      | no    | no   | no  | no",
                "encrypted_verify_certificate       | yes    | yes     | yes      | yes   | yes  | yes | no",
            ),
            table(SqlServerTlsContract),
        )
    }

    @Test
    fun `a mode cannot promise what contradicts itself`() {
        fun mode(
            name: String = "mode",
            encrypts: Boolean = true,
            verifiesChain: Boolean = false,
            encryptsWhenOffered: Boolean = encrypts,
        ) =
            TlsModeContract(
                mode = name,
                encrypts = encrypts,
                verifiesChain = verifiesChain,
                verifiesHostName = false,
                takesCaCertificate = false,
                takesClientCertificate = false,
                encryptsWhenOffered = encryptsWhenOffered,
            )

        assertThrows(IllegalArgumentException::class.java) { mode(name = "") }
        assertThrows(IllegalArgumentException::class.java) { mode(name = "a/b") }
        assertThrows(IllegalArgumentException::class.java) { mode(encryptsWhenOffered = false) }
        assertThrows(IllegalArgumentException::class.java) {
            mode(encrypts = false, verifiesChain = true)
        }
        assertEquals(false, mode(encrypts = false).encryptsWhenRequired)
    }

    private fun table(contract: TlsContract): List<String> {
        fun text(value: Boolean): String = if (value) "yes" else "no"
        val rows: List<List<String>> =
            listOf(
                listOf("mode", "always", "offered", "required", "chain", "host", "CA", "client"),
            ) +
                contract.modes.map {
                    listOf(
                        it.mode,
                        text(it.encrypts),
                        text(it.encryptsWhenOffered),
                        text(it.encryptsWhenRequired),
                        text(it.verifiesChain),
                        text(it.verifiesHostName),
                        text(it.takesCaCertificate),
                        text(it.takesClientCertificate),
                    )
                }
        val widths: List<Int> =
            rows.first().indices.map { column -> rows.maxOf { it[column].length } }
        return rows.map { row ->
            row.mapIndexed { column, cell -> cell.padEnd(widths[column]) }
                .joinToString(" | ")
                .trimEnd()
        }
    }
}
