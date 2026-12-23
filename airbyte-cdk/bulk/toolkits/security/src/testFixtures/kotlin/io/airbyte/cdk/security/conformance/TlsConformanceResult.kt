/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.nio.file.Files
import java.nio.file.Path

/** How one case of the suite ended. [text] is the value in the result file. */
enum class CaseOutcome(val text: String) {
    /** The connector does what the contract says. */
    PASS("pass"),

    /** The case fails and the connector lists it in its known gaps. */
    GAP("gap"),

    /** The case did not run, for example because the fixture cannot give the server setting. */
    SKIPPED("skipped"),

    /** The case fails and no known gap covers it. */
    FAIL("fail"),

    /** The case passes although the connector lists it in its known gaps. */
    STALE_GAP("stale-gap");

    internal companion object {
        fun of(text: String): CaseOutcome =
            entries.firstOrNull { it.text == text }
                ?: throw IllegalArgumentException("'$text' is not an outcome of a case")
    }
}

/**
 * The result of one run of the suite for one connector: the contract it ran with, the outcome of
 * every case, and the known gaps the connector declares.
 *
 * [TlsConformanceTest] writes it to `<database>-<side>.json`; [TlsParityMatrix] reads the files of
 * the two connectors of a pair.
 */
data class TlsConformanceResult(
    val database: String,
    val side: Side,
    /** The modes of the contract with what each one promises, in the order of the contract. */
    val contract: List<TlsModeContract>,
    /** Case id (`<mode>/<case>`) to outcome, in the order of the suite. */
    val outcomes: Map<String, CaseOutcome>,
    val knownGaps: List<KnownGap>,
    /** Case id to one line that says why, for the cases that did not pass. */
    val details: Map<String, String> = emptyMap(),
) {
    /** The names of the modes of the contract, in its order. */
    val modes: List<String>
        get() = contract.map { it.mode }

    /** True when no case failed and no known gap is stale. Gaps and skipped cases are allowed. */
    val succeeded: Boolean
        get() = outcomes.values.none { it == CaseOutcome.FAIL || it == CaseOutcome.STALE_GAP }

    /** The mode × case table as text: one row for each case, one column for each mode. */
    fun matrix(): String {
        val caseNames: List<String> =
            outcomes.keys.map { caseName(it) }.distinct().sortedBy { ConformanceCases.rank(it) }
        val header: List<String> = listOf("case") + modes
        val rows: List<List<String>> = caseNames.map { name ->
            listOf(name) + modes.map { mode -> outcomes["$mode/$name"]?.text ?: "-" }
        }
        return "TLS conformance: $database ${side.name.lowercase()}\n" +
            TextTable.render(listOf(header) + rows)
    }

    /** Writes the result to `<database>-<side>.json` in [directory] and returns the file. */
    fun write(directory: Path): Path {
        val root: ObjectNode = MAPPER.createObjectNode()
        root.put("database", database)
        root.put("side", side.name.lowercase())
        root.putArray("modes").also { array -> modes.forEach(array::add) }
        root.putObject("contract").also { node ->
            contract.forEach { mode ->
                val flags: ObjectNode = node.putObject(mode.mode)
                FLAGS.forEach { (name, flag) -> flags.put(name, flag(mode)) }
            }
        }
        root.putObject("outcomes").also { node ->
            outcomes.forEach { (id, outcome) -> node.put(id, outcome.text) }
        }
        root.putArray("knownGaps").also { array ->
            knownGaps.forEach { gap ->
                array
                    .addObject()
                    .put("caseId", gap.caseId)
                    .put("reason", gap.reason)
                    .put("trackingUrl", gap.trackingUrl)
                    .put("finding", gap.finding)
            }
        }
        root.putObject("details").also { node ->
            details.forEach { (id, text) -> node.put(id, text) }
        }
        Files.createDirectories(directory)
        val file: Path = directory.resolve(fileName(database, side))
        Files.writeString(
            file,
            MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n",
        )
        return file
    }

    companion object {
        private val MAPPER = ObjectMapper()

        /** The promises of a mode, by their names in the result file. */
        private val FLAGS: List<Pair<String, (TlsModeContract) -> Boolean>> =
            listOf(
                "encrypts" to { it.encrypts },
                "verifiesChain" to { it.verifiesChain },
                "verifiesHostName" to { it.verifiesHostName },
                "takesCaCertificate" to { it.takesCaCertificate },
                "takesClientCertificate" to { it.takesClientCertificate },
                "encryptsWhenOffered" to { it.encryptsWhenOffered },
                "encryptsWhenRequired" to { it.encryptsWhenRequired },
            )

        /** The name of the result file of one connector. */
        fun fileName(database: String, side: Side): String =
            "$database-${side.name.lowercase()}.json"

        /**
         * Reads a file that [write] wrote.
         *
         * @throws IllegalArgumentException when the file is not a result of the suite.
         */
        fun read(file: Path): TlsConformanceResult {
            val root: JsonNode = MAPPER.readTree(Files.readString(file))
            fun text(node: JsonNode, name: String): String =
                node.get(name)?.takeIf { it.isTextual }?.asText()
                    ?: throw IllegalArgumentException("$file has no text value '$name'")
            val side: Side =
                Side.entries.firstOrNull { it.name.lowercase() == text(root, "side") }
                    ?: throw IllegalArgumentException("$file has no known side")
            val outcomes = LinkedHashMap<String, CaseOutcome>()
            root.get("outcomes")?.properties()?.forEach { (id, outcome) ->
                outcomes[id] = CaseOutcome.of(outcome.asText())
            }
            val details = LinkedHashMap<String, String>()
            root.get("details")?.properties()?.forEach { (id, line) -> details[id] = line.asText() }
            val contract: List<TlsModeContract> =
                (root.get("modes")?.map { it.asText() } ?: emptyList()).map { mode ->
                    val flags: JsonNode =
                        root.get("contract")?.get(mode)
                            ?: throw IllegalArgumentException(
                                "$file has no contract for the mode '$mode'",
                            )
                    fun flag(name: String): Boolean =
                        flags.get(name)?.takeIf { it.isBoolean }?.asBoolean()
                            ?: throw IllegalArgumentException(
                                "$file has no value '$name' for the mode '$mode'",
                            )
                    TlsModeContract(
                        mode = mode,
                        encrypts = flag("encrypts"),
                        verifiesChain = flag("verifiesChain"),
                        verifiesHostName = flag("verifiesHostName"),
                        takesCaCertificate = flag("takesCaCertificate"),
                        takesClientCertificate = flag("takesClientCertificate"),
                        encryptsWhenOffered = flag("encryptsWhenOffered"),
                        encryptsWhenRequired = flag("encryptsWhenRequired"),
                    )
                }
            return TlsConformanceResult(
                database = text(root, "database"),
                side = side,
                contract = contract,
                outcomes = outcomes,
                knownGaps =
                    root.get("knownGaps")?.map {
                        KnownGap(
                            text(it, "caseId"),
                            text(it, "reason"),
                            text(it, "trackingUrl"),
                            text(it, "finding"),
                        )
                    } ?: emptyList(),
                details = details,
            )
        }

        /** The part of a case id after the mode. */
        internal fun caseName(caseId: String): String = caseId.substringAfter('/')
    }
}

/** Left-aligned columns, two spaces apart. */
internal object TextTable {
    fun render(rows: List<List<String>>): String {
        val widths: List<Int> =
            (0 until rows.maxOf { it.size }).map { column ->
                rows.maxOf { it.getOrElse(column) { "" }.length }
            }
        return rows.joinToString("\n") { row ->
            row.mapIndexed { column, cell -> cell.padEnd(widths[column]) }
                .joinToString("  ")
                .trimEnd()
        }
    }
}
