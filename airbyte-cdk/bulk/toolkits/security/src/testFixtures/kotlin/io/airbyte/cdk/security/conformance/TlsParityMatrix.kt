/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Path

/**
 * The results of the source and of the destination of one database, side by side.
 *
 * An outcome `skipped` means that the case was not verified. It is never counted as a case that
 * passed.
 *
 * Parity is reached when [differences] is empty, which takes all of this:
 * 1. Each result has at least one case, and at least one of its cases passed. A result without
 *    cases, or with skipped cases only, verifies nothing.
 * 2. Neither connector declares a known gap.
 * 3. Both results have the same modes, with the same promises for each mode.
 * 4. A case that both connectors have ended the same way on both sides: it passed on both, or it
 *    was skipped on both. A case that one side passed and the other side skipped is a difference,
 *    and so is every `fail`, `gap` and `stale-gap`.
 * 5. A case that only one connector has is one that depends on the side (the Cloud rule of an
 *    operation, the user parameter, change data capture), and it passed or was skipped.
 *
 * The cases that were skipped under rule 4 or 5 are in [notVerified]: parity is then reached for
 * the cases that ran, and [render] lists the others.
 */
data class TlsParityMatrix(
    val database: String,
    val rows: List<Row>,
    val sourceGaps: List<KnownGap>,
    val destinationGaps: List<KnownGap>,
    /** One line for each reason why parity is not reached. Empty when it is. */
    val differences: List<String>,
    /** The ids of the cases that no side verified: skipped on both sides, or on their only side. */
    val notVerified: List<String> = emptyList(),
) {
    /** The outcomes of one case. Null: the connector of that side does not have the case. */
    data class Row(val caseId: String, val source: CaseOutcome?, val destination: CaseOutcome?)

    val parityReached: Boolean
        get() = differences.isEmpty()

    /**
     * The table, then `Parity reached.` or the list of differences. After `Parity reached.` comes
     * the list of the cases that were not verified, when there are any.
     */
    fun render(): String {
        val table: List<List<String>> =
            listOf(listOf("case", "source", "destination")) +
                rows.map {
                    listOf(it.caseId, it.source?.text ?: "-", it.destination?.text ?: "-")
                }
        val verdict: String =
            if (parityReached && notVerified.isEmpty()) {
                "Parity reached."
            } else if (parityReached) {
                "Parity reached. Not verified, because skipped:\n" +
                    notVerified.joinToString("\n") { "- $it" }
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
            for ((side, result) in listOf("source" to source, "destination" to destination)) {
                when {
                    result.outcomes.isEmpty() ->
                        differences += "the result of the $side has no case"
                    result.outcomes.values.none { it == CaseOutcome.PASS } ->
                        differences += "no case of the $side passed"
                }
            }
            if (source.modes != destination.modes) {
                differences +=
                    "the modes differ: source ${source.modes}, destination ${destination.modes}"
            } else {
                source.contract.zip(destination.contract).forEach { (ofSource, ofDestination) ->
                    if (ofSource != ofDestination) {
                        differences +=
                            "the contract of the mode ${ofSource.mode} differs: " +
                                "source $ofSource, destination $ofDestination"
                    }
                }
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
                notVerified =
                    rows
                        .filter { row ->
                            listOfNotNull(row.source, row.destination).all {
                                it == CaseOutcome.SKIPPED
                            }
                        }
                        .map { it.caseId },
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
