/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The result file of the suite and the parity matrix of a pair of connectors. */
class TlsParityMatrixTest {
    @TempDir lateinit var directory: Path

    private val contract =
        listOf(
            TlsModeContract(
                mode = "plain",
                encrypts = false,
                verifiesChain = false,
                verifiesHostName = false,
                takesCaCertificate = false,
                takesClientCertificate = false,
                encryptsWhenOffered = true,
            ),
            TlsModeContract(
                mode = "verify",
                encrypts = true,
                verifiesChain = true,
                verifiesHostName = true,
                takesCaCertificate = true,
                takesClientCertificate = true,
            ),
        )
    private val modes = contract.map { it.mode }

    /** What a source and a destination share, all passed. */
    private val shared: Map<String, CaseOutcome> =
        modes
            .flatMap { mode ->
                listOf("connects", "tls-required", "cloud-rule/check", "files").map { "$mode/$it" }
            }
            .associateWith { CaseOutcome.PASS }

    private fun source(
        outcomes: Map<String, CaseOutcome> = emptyMap(),
        gaps: List<KnownGap> = emptyList(),
    ): TlsConformanceResult =
        TlsConformanceResult(
            database = "example",
            side = Side.SOURCE,
            contract = contract,
            outcomes =
                shared +
                    mapOf(
                        "plain/cloud-rule/discover" to CaseOutcome.PASS,
                        "verify/cloud-rule/discover" to CaseOutcome.PASS,
                        "verify/cloud-downgrade" to CaseOutcome.PASS,
                        "verify/cdc" to CaseOutcome.PASS,
                    ) +
                    outcomes,
            knownGaps = gaps,
        )

    private fun destination(
        outcomes: Map<String, CaseOutcome> = emptyMap(),
        gaps: List<KnownGap> = emptyList(),
    ): TlsConformanceResult =
        TlsConformanceResult(
            database = "example",
            side = Side.DESTINATION,
            contract = contract,
            outcomes =
                shared +
                    mapOf(
                        "plain/cloud-rule/write" to CaseOutcome.PASS,
                        "verify/cloud-rule/write" to CaseOutcome.PASS,
                    ) +
                    outcomes,
            knownGaps = gaps,
        )

    @Test
    fun `parity is reached when both sides pass the same cases without a gap`() {
        val matrix: TlsParityMatrix = TlsParityMatrix.of(source(), destination())

        assertTrue(matrix.parityReached)
        assertEquals(emptyList<String>(), matrix.differences)
        assertEquals(
            """
            TLS parity: example
            case                        source  destination
            plain/connects              pass    pass
            plain/tls-required          pass    pass
            plain/cloud-rule/check      pass    pass
            plain/files                 pass    pass
            verify/connects             pass    pass
            verify/tls-required         pass    pass
            verify/cloud-rule/check     pass    pass
            verify/files                pass    pass
            plain/cloud-rule/discover   pass    -
            verify/cloud-rule/discover  pass    -
            verify/cloud-downgrade      pass    -
            verify/cdc                  pass    -
            plain/cloud-rule/write      -       pass
            verify/cloud-rule/write     -       pass
            Parity reached.
            """
                .trimIndent(),
            matrix.render(),
        )
    }

    @Test
    fun `a case that the server cannot serve is skipped on both sides`() {
        val skipped = mapOf("verify/tls-required" to CaseOutcome.SKIPPED)
        val matrix: TlsParityMatrix = TlsParityMatrix.of(source(skipped), destination(skipped))

        assertTrue(matrix.parityReached)
        // The case is not verified, and the verdict says so.
        assertEquals(listOf("verify/tls-required"), matrix.notVerified)
        assertTrue(
            matrix
                .render()
                .endsWith(
                    "Parity reached. Not verified, because skipped:\n- verify/tls-required",
                ),
            matrix.render(),
        )
    }

    @Test
    fun `a result without a case that passed is never parity`() {
        val allSkipped: (TlsConformanceResult) -> TlsConformanceResult = { result ->
            result.copy(outcomes = result.outcomes.mapValues { CaseOutcome.SKIPPED })
        }
        val empty: (TlsConformanceResult) -> TlsConformanceResult = { result ->
            result.copy(outcomes = emptyMap())
        }

        val bothSkipped: TlsParityMatrix =
            TlsParityMatrix.of(allSkipped(source()), allSkipped(destination()))
        assertFalse(bothSkipped.parityReached)
        assertEquals(
            listOf("no case of the source passed", "no case of the destination passed"),
            bothSkipped.differences,
        )
        assertTrue(bothSkipped.render().contains("Parity not reached:"))

        val bothEmpty: TlsParityMatrix = TlsParityMatrix.of(empty(source()), empty(destination()))
        assertFalse(bothEmpty.parityReached)
        assertEquals(
            listOf(
                "the result of the source has no case",
                "the result of the destination has no case",
            ),
            bothEmpty.differences,
        )

        // One side is enough.
        assertFalse(TlsParityMatrix.of(source(), allSkipped(destination())).parityReached)
        assertFalse(TlsParityMatrix.of(empty(source()), destination()).parityReached)

        // The same from files.
        val sourceFile: Path = allSkipped(source()).write(directory)
        val destinationFile: Path = allSkipped(destination()).write(directory)
        assertFalse(TlsParityMatrix.of(sourceFile, destinationFile).parityReached)
    }

    @Test
    fun `a known gap of either side prevents parity`() {
        val gap =
            KnownGap(
                "verify/connects",
                "not yet",
                "https://example.com/issues/7",
                "expected success",
            )
        val failing = mapOf("verify/connects" to CaseOutcome.GAP)

        val ofSource: TlsParityMatrix =
            TlsParityMatrix.of(source(failing, listOf(gap)), destination())
        assertFalse(ofSource.parityReached)
        assertEquals(
            listOf(
                "known gap of the source: verify/connects: not yet (https://example.com/issues/7)",
                "verify/connects: source gap, destination pass",
            ),
            ofSource.differences,
        )
        assertEquals(listOf(gap), ofSource.sourceGaps)
        assertTrue(
            ofSource
                .render()
                .endsWith(
                    "Parity not reached:\n" +
                        "- known gap of the source: verify/connects: not yet " +
                        "(https://example.com/issues/7)\n" +
                        "- verify/connects: source gap, destination pass",
                ),
        )

        val ofBoth: TlsParityMatrix =
            TlsParityMatrix.of(source(failing, listOf(gap)), destination(failing, listOf(gap)))
        assertEquals(
            listOf(
                "known gap of the source: verify/connects: not yet (https://example.com/issues/7)",
                "known gap of the destination: verify/connects: not yet " +
                    "(https://example.com/issues/7)",
                "verify/connects: gap on both sides",
            ),
            ofBoth.differences,
        )
    }

    @Test
    fun `outcomes that differ or fail prevent parity`() {
        assertEquals(
            listOf("plain/files: source pass, destination skipped"),
            TlsParityMatrix.of(
                    source(),
                    destination(mapOf("plain/files" to CaseOutcome.SKIPPED)),
                )
                .differences,
        )
        assertEquals(
            listOf("plain/files: fail on both sides"),
            TlsParityMatrix.of(
                    source(mapOf("plain/files" to CaseOutcome.FAIL)),
                    destination(mapOf("plain/files" to CaseOutcome.FAIL)),
                )
                .differences,
        )
        assertEquals(
            listOf("verify/connects: source stale-gap, destination pass"),
            TlsParityMatrix.of(
                    source(mapOf("verify/connects" to CaseOutcome.STALE_GAP)),
                    destination(),
                )
                .differences,
        )
    }

    @Test
    fun `a case of one side only must be one that depends on the side, and must not fail`() {
        assertEquals(
            listOf("verify/cdc: fail on the source"),
            TlsParityMatrix.of(source(mapOf("verify/cdc" to CaseOutcome.FAIL)), destination())
                .differences,
        )
        assertEquals(
            listOf("verify/client-certificate: only the destination has this case"),
            TlsParityMatrix.of(
                    source(),
                    destination(mapOf("verify/client-certificate" to CaseOutcome.PASS)),
                )
                .differences,
        )
        // Skipped on its only side: no difference, and listed as not verified.
        val oneSided: TlsParityMatrix =
            TlsParityMatrix.of(
                source(
                    mapOf(
                        "verify/cloud-rule/discover" to CaseOutcome.SKIPPED,
                        "verify/cdc" to CaseOutcome.SKIPPED,
                    ),
                ),
                destination(),
            )
        assertTrue(oneSided.parityReached)
        assertEquals(listOf("verify/cloud-rule/discover", "verify/cdc"), oneSided.notVerified)
    }

    @Test
    fun `different modes prevent parity`() {
        val other: TlsConformanceResult = destination().copy(contract = contract.take(1))

        assertEquals(
            listOf("the modes differ: source [plain, verify], destination [plain]"),
            TlsParityMatrix.of(source(), other).differences,
        )
    }

    @Test
    fun `the same modes with other promises prevent parity`() {
        // The destination ran with a contract in which the mode verify does not check the name.
        val weaker: TlsModeContract = contract[1].copy(verifiesHostName = false)
        val other: TlsConformanceResult = destination().copy(contract = listOf(contract[0], weaker))
        val matrix: TlsParityMatrix = TlsParityMatrix.of(source(), other)

        assertFalse(matrix.parityReached)
        assertEquals(
            listOf(
                "the contract of the mode verify differs: source ${contract[1]}, " +
                    "destination $weaker",
            ),
            matrix.differences,
        )
        // The promises are in the file.
        assertEquals(other, TlsConformanceResult.read(other.write(directory)))
    }

    @Test
    fun `the two files must be a source and a destination of one database`() {
        assertThrows(IllegalArgumentException::class.java) {
            TlsParityMatrix.of(destination(), source())
        }
        assertThrows(IllegalArgumentException::class.java) {
            TlsParityMatrix.of(source(), source())
        }
        assertThrows(IllegalArgumentException::class.java) {
            TlsParityMatrix.of(source(), destination().copy(database = "another"))
        }
    }

    @Test
    fun `the matrix is built from the two result files`() {
        val gap =
            KnownGap(
                "verify/connects",
                "not yet",
                "https://example.com/issues/7",
                "expected success",
            )
        val sourceResult: TlsConformanceResult =
            source(mapOf("verify/connects" to CaseOutcome.GAP), listOf(gap))
                .copy(details = mapOf("verify/connects" to "Known gap: not yet"))
        val sourceFile: Path = sourceResult.write(directory)
        val destinationFile: Path = destination().write(directory)

        assertEquals(directory.resolve("example-source.json"), sourceFile)
        assertEquals(directory.resolve("example-destination.json"), destinationFile)
        assertEquals(sourceResult, TlsConformanceResult.read(sourceFile))
        assertEquals(
            TlsParityMatrix.of(sourceResult, destination()),
            TlsParityMatrix.of(sourceFile, destinationFile),
        )
        assertTrue(
            TlsParityMatrix.of(
                    source().write(directory),
                    destinationFile,
                )
                .parityReached,
        )
    }

    @Test
    fun `the result file is JSON with the outcome of each case`() {
        val gap =
            KnownGap(
                "verify/connects",
                "not yet",
                "https://example.com/issues/7",
                "expected success",
            )
        val result =
            TlsConformanceResult(
                database = "example",
                side = Side.DESTINATION,
                contract = contract,
                outcomes =
                    linkedMapOf(
                        "plain/connects" to CaseOutcome.PASS,
                        "verify/connects" to CaseOutcome.GAP,
                        "verify/tls-required" to CaseOutcome.SKIPPED,
                    ),
                knownGaps = listOf(gap),
                details = mapOf("verify/tls-required" to "the server cannot run without TLS"),
            )
        val expected =
            """
            {
              "database" : "example",
              "side" : "destination",
              "modes" : [ "plain", "verify" ],
              "contract" : {
                "plain" : {
                  "encrypts" : false,
                  "verifiesChain" : false,
                  "verifiesHostName" : false,
                  "takesCaCertificate" : false,
                  "takesClientCertificate" : false,
                  "encryptsWhenOffered" : true,
                  "encryptsWhenRequired" : false
                },
                "verify" : {
                  "encrypts" : true,
                  "verifiesChain" : true,
                  "verifiesHostName" : true,
                  "takesCaCertificate" : true,
                  "takesClientCertificate" : true,
                  "encryptsWhenOffered" : true,
                  "encryptsWhenRequired" : true
                }
              },
              "outcomes" : {
                "plain/connects" : "pass",
                "verify/connects" : "gap",
                "verify/tls-required" : "skipped"
              },
              "knownGaps" : [ {
                "caseId" : "verify/connects",
                "reason" : "not yet",
                "trackingUrl" : "https://example.com/issues/7",
                "finding" : "expected success"
              } ],
              "details" : {
                "verify/tls-required" : "the server cannot run without TLS"
              }
            }
            """
                .trimIndent() + "\n"

        assertEquals(expected, Files.readString(result.write(directory)))
        assertTrue(result.succeeded)
        assertFalse(result.copy(outcomes = mapOf("a/b" to CaseOutcome.FAIL)).succeeded)
        assertFalse(result.copy(outcomes = mapOf("a/b" to CaseOutcome.STALE_GAP)).succeeded)
    }

    @Test
    fun `a file that is not a result is refused`() {
        val file: Path = directory.resolve("other.json")
        Files.writeString(file, """{"database":"example","side":"sideways","outcomes":{}}""")
        assertThrows(IllegalArgumentException::class.java) { TlsConformanceResult.read(file) }

        Files.writeString(
            file,
            """{"database":"example","side":"source","outcomes":{"a/b":"maybe"}}""",
        )
        assertThrows(IllegalArgumentException::class.java) { TlsConformanceResult.read(file) }

        // A file without the promises of its modes.
        Files.writeString(
            file,
            """{"database":"example","side":"source","modes":["plain"],"outcomes":{"a/b":"pass"}}""",
        )
        assertThrows(IllegalArgumentException::class.java) { TlsConformanceResult.read(file) }
    }
}
