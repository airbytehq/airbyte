/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Path

/**
 * The results of the source and of the destination of one database, side by side.
 *
 * Parity is reached when [differences] is empty:
 * - neither connector declares a known gap;
 * - both results have the same modes;
 * - every case that both connectors have ended the same way on both sides, and not with a failure;
 * - a case that only one connector has is one that depends on the side (the Cloud rule of an
 *   operation, the user parameter, change data capture) and it passed or was skipped.
 */
data class TlsParityMatrix(
    val database: String,
    val rows: List<Row>,
    val sourceGaps: List<KnownGap>,
    val destinationGaps: List<KnownGap>,
    /** One line for each reason why parity is not reached. Empty when it is. */
    val differences: List<String>,
) {
    /** The outcomes of one case. Null: the connector of that side does not have the case. */
    data class Row(val caseId: String, val source: CaseOutcome?, val destination: CaseOutcome?)

    val parityReached: Boolean
        get() = differences.isEmpty()

    /** The table, then `Parity reached.` or the list of differences. */
    fun render(): String {
        val table: List<List<String>> =
            listOf(listOf("case", "source", "destination")) +
                rows.map {
                    listOf(it.caseId, it.source?.text ?: "-", it.destination?.text ?: "-")
                }
        val verdict: String =
            if (parityReached) {
                "Parity reached."
            } else {
                "Parity not reached:\n" + differences.joinToString("\n") { "- $it" }
            }
        return "TLS parity: $database\n${TextTable.render(table)}\n$verdict"
    }

    companion object {
        /** The case kinds that depend on the operations and the settings of one side. */
        private val SIDE_SPECIFIC =
            listOf(
                Regex("${ConformanceCases.CLOUD_RULE}/.+"),
                Regex(ConformanceCases.CLOUD_DOWNGRADE),
                Regex(ConformanceCases.CDC),
            )

        /**
         * Merges the result files of the two connectors of a database.
         *
         * @throws IllegalArgumentException when a file is not a result of the suite, when the files
         *   are of different databases, or when they are not one of each side.
         */
        fun of(sourceFile: Path, destinationFile: Path): TlsParityMatrix =
            of(TlsConformanceResult.read(sourceFile), TlsConformanceResult.read(destinationFile))

        /** @throws IllegalArgumentException as the function for files. */
        fun of(source: TlsConformanceResult, destination: TlsConformanceResult): TlsParityMatrix {
            require(source.side == Side.SOURCE) { "The first result is not the one of a source" }
            require(destination.side == Side.DESTINATION) {
                "The second result is not the one of a destination"
            }
            require(source.database == destination.database) {
                "The results are of different databases: " +
                    "${source.database} and ${destination.database}"
            }
            val ids: List<String> = (source.outcomes.keys + destination.outcomes.keys).distinct()
            val rows: List<Row> = ids.map { Row(it, source.outcomes[it], destination.outcomes[it]) }
            val differences = mutableListOf<String>()
            if (source.modes != destination.modes) {
                differences +=
                    "the modes differ: source ${source.modes}, destination ${destination.modes}"
            }
            source.knownGaps.forEach { differences += "known gap of the source: ${describe(it)}" }
            destination.knownGaps.forEach {
                differences += "known gap of the destination: ${describe(it)}"
            }
            rows.forEach { row -> difference(row)?.let { differences += it } }
            return TlsParityMatrix(
                database = source.database,
                rows = rows,
                sourceGaps = source.knownGaps,
                destinationGaps = destination.knownGaps,
                differences = differences,
            )
        }

        private fun difference(row: Row): String? {
            val source: CaseOutcome? = row.source
            val destination: CaseOutcome? = row.destination
            if (source != null && destination != null) {
                return when {
                    source != destination ->
                        "${row.caseId}: source ${source.text}, destination ${destination.text}"
                    source in AGREEABLE -> null
                    else -> "${row.caseId}: ${source.text} on both sides"
                }
            }
            val side: String = if (source != null) "source" else "destination"
            val outcome: CaseOutcome = source ?: destination!!
            val name: String = TlsConformanceResult.caseName(row.caseId)
            return when {
                SIDE_SPECIFIC.none { it.matches(name) } ->
                    "${row.caseId}: only the $side has this case"
                outcome in AGREEABLE -> null
                else -> "${row.caseId}: ${outcome.text} on the $side"
            }
        }

        private fun describe(gap: KnownGap): String =
            "${gap.caseId}: ${gap.reason} (${gap.trackingUrl})"

        private val AGREEABLE = setOf(CaseOutcome.PASS, CaseOutcome.SKIPPED)
    }
}
