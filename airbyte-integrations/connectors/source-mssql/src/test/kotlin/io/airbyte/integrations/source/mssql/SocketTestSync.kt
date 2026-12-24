/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.protocol.AirbyteValueProtobufDecoder
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.protobuf.AirbyteMessage.AirbyteMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteRecordMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf.ValueCase
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * A READ in a process of its own, like in production, with the test at the other end of its
 * sockets.
 *
 * The records and the states are treated like in the load CDK, which can't be on the classpath of a
 * source:
 * - `DestinationStream.airbyteValueProxyFieldAccessors` and `ProtobufConverter`: a value belongs to
 *   the column at its position in the sorted columns of the configured catalog, and has its type.
 * - `StateStore`: a state is committed when the ones before it are, going by its `id`, and when as
 *   many records as it counts have its `partition_id`.
 */
class SocketTestSync(
    private val format: String,
    config: MsSqlServerSourceConfigurationSpecification,
    private val catalog: ConfiguredAirbyteCatalog,
    states: List<AirbyteStateMessage>,
    numSockets: Int,
    jvmArguments: List<String> = emptyList(),
    /** The source is held up as soon as the buffers are full for as long as this takes. */
    private val onRecord: (SocketTestSync, Record) -> Unit = { _, _ -> },
    /** When set, connects once and only this long after a socket is there, like a destination. */
    private val connectAfter: Duration? = null,
) {
    data class Record(val stream: String, val partitionId: String, val data: Map<String, Any?>) {
        val cursor: Long?
            get() = (data["_ab_cdc_cursor"] as BigDecimal?)?.toLong()

        val isDelete: Boolean
            get() = data["_ab_cdc_deleted_at"] != null
    }

    /** Either a [Record] or an [AirbyteMessage], in the order of arrival. */
    val messages = mutableListOf<Any>()
    val records: List<Record>
        get() = messages.filterIsInstance<Record>()

    val states: List<AirbyteStateMessage>
        get() = messages.filterIsInstance<AirbyteMessage>().mapNotNull { it.state }

    /** These only go to the standard output. */
    val errors: List<String>
    private val process: Process
    private val problems = ConcurrentLinkedQueue<Throwable>()
    private var isKilled = false
    private val decoder = AirbyteValueProtobufDecoder()
    private val columns: Map<String, List<Pair<String, JsonNode>>> =
        catalog.streams.associate { configured ->
            configured.stream.name to
                configured.stream.jsonSchema["properties"]
                    .properties()
                    .map { it.key to it.value }
                    .sortedBy { it.first }
        }

    init {
        // The path of a socket can't be long.
        val dir: Path = Files.createTempDirectory(Path.of("/tmp"), "ct")
        fun file(name: String, contents: Any): String =
            dir.resolve(name)
                .also { Files.writeString(it, Jsons.writeValueAsString(contents)) }
                .toString()
        val sockets: List<Path> = List(numSockets) { dir.resolve("s$it") }
        val builder =
            ProcessBuilder(
                "${System.getProperty("java.home")}/bin/java",
                "-Xmx512m",
                "-Dlog4j.encoder.byteBufferSize=32768",
                *jvmArguments.toTypedArray(),
                MsSqlServerSource::class.java.name,
                "--read",
                "--config=${file("config", config)}",
                "--catalog=${file("catalog", catalog)}",
                "--state=${file("state", states)}",
            )
        builder.environment() +=
            mapOf(
                "CLASSPATH" to System.getProperty("java.class.path"),
                "DATA_CHANNEL_MEDIUM" to "SOCKET",
                "DATA_CHANNEL_FORMAT" to format,
                "DATA_CHANNEL_SOCKET_PATHS" to sockets.joinToString(","),
            )
        val output: Path = dir.resolve("output")
        process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start()
        try {
            sockets
                .map { thread { runCatching { listen(it) }.onFailure(problems::add) } }
                .forEach { it.join() }
            assertTrue(process.waitFor(1, TimeUnit.MINUTES), "The source doesn't stop.")
        } finally {
            process.destroyForcibly().waitFor()
        }
        val lines: List<String> = Files.readAllLines(output)
        problems.firstOrNull()?.let {
            throw AssertionError("$it\n" + lines.takeLast(60).joinToString("\n"), it)
        }
        errors =
            lines
                .filter { it.trim().startsWith("{") }
                .mapNotNull { runCatching { Jsons.readTree(it) }.getOrNull() }
                .mapNotNull { it["trace"]?.get("error") }
                .map { "${it["failure_type"]?.asText()}: ${it["message"]?.asText()}" }
        if (!isKilled) assertEquals(errors.isEmpty(), process.exitValue() == 0, "$errors")
        dir.toFile().deleteRecursively()
    }

    fun kill() {
        isKilled = true
        process.destroyForcibly().waitFor()
    }

    private fun listen(path: Path) {
        (connect(path) ?: return).use { channel ->
            val input: InputStream = Channels.newInputStream(channel).buffered()
            try {
                val messages: Sequence<Any> =
                    if (format == "PROTOBUF") {
                        generateSequence { AirbyteMessageProtobuf.parseDelimitedFrom(input) }
                            .mapNotNull(::protobufMessage)
                    } else {
                        input
                            .bufferedReader()
                            .lineSequence()
                            .filter { it.isNotBlank() }
                            .map { jsonMessage(Jsons.readTree(it)) }
                    }
                for (message in messages) {
                    synchronized(this) {
                        if (isKilled) return
                        this.messages += message
                        if (message is Record) onRecord(this, message)
                    }
                }
            } catch (e: IOException) {
                // A message which was cut off.
                if (!isKilled) throw e
            }
        }
    }

    /** Null when the source stops before it opens its sockets. */
    private fun connect(path: Path): SocketChannel? {
        while (connectAfter != null && process.isAlive) {
            if (Files.exists(path)) {
                Thread.sleep(connectAfter.toMillis())
                return SocketChannel.open(UnixDomainSocketAddress.of(path))
            }
            Thread.sleep(10)
        }
        while (process.isAlive) {
            try {
                return SocketChannel.open(UnixDomainSocketAddress.of(path))
            } catch (_: IOException) {
                Thread.sleep(10)
            }
        }
        return null
    }

    private fun jsonMessage(json: JsonNode): Any {
        if (json["type"].asText() != "RECORD") {
            return Jsons.treeToValue(json, AirbyteMessage::class.java)
        }
        val record: JsonNode = json["record"]
        val stream: String = record["stream"].asText()
        val columns: List<Pair<String, JsonNode>> = columns.getValue(stream)
        val data: JsonNode = record["data"]
        // The meta columns are there even when they are not selected, and then they are ignored.
        assertEquals(
            columns.map { it.first }.toSet(),
            data.fieldNames().asSequence().toSet() - unselectedMetaColumns(stream),
            "columns of $stream",
        )
        return Record(
            stream,
            record["partition_id"].asText(),
            columns.associate { (name: String, type: JsonNode) ->
                val value: JsonNode = data[name]
                name to if (value.isNull) null else normalize(type, value.asText())
            },
        )
    }

    private fun unselectedMetaColumns(stream: String): Set<String> {
        val selected: Set<String> = columns.getValue(stream).map { it.first }.toSet()
        // A stream which has none of them is not decorated.
        if (selected.none { it.startsWith("_ab_") }) return emptySet()
        return setOf("_ab_cdc_cursor", "_ab_cdc_updated_at", "_ab_cdc_deleted_at") - selected
    }

    private fun protobufMessage(message: AirbyteMessageProtobuf): Any? {
        if (message.hasProbe()) return null
        if (!message.hasRecord()) {
            return Jsons.readValue(message.airbyteProtocolMessage, AirbyteMessage::class.java)
        }
        val record: AirbyteRecordMessageProtobuf = message.record
        val columns: List<Pair<String, JsonNode>> = columns.getValue(record.streamName)
        assertEquals(columns.size, record.dataCount, "number of values of ${record.streamName}")
        return Record(
            record.streamName,
            record.partitionId,
            columns
                .mapIndexed { i, (name: String, type: JsonNode) ->
                    val value = record.getData(i)
                    if (value.valueCase != ValueCase.NULL) {
                        assertTrue(
                            value.valueCase in valueCases(type),
                            "${value.valueCase} for column $name of type $type",
                        )
                    }
                    name to decoder.decode(value)?.let { normalize(type, it) }
                }
                .toMap(),
        )
    }

    private fun valueCases(type: JsonNode): Set<ValueCase> =
        when {
            type["type"].asText() == "number" && type["airbyte_type"]?.asText() == "integer" ->
                setOf(ValueCase.INTEGER, ValueCase.BIG_INTEGER)
            type["type"].asText() == "number" -> setOf(ValueCase.NUMBER, ValueCase.BIG_DECIMAL)
            type["type"].asText() == "boolean" -> setOf(ValueCase.BOOLEAN)
            type["format"]?.asText() == "date-time" -> setOf(ValueCase.TIMESTAMP_WITHOUT_TIMEZONE)
            else -> setOf(ValueCase.STRING)
        }

    /** The states which the platform would hand to the next sync, by stream. */
    fun committed(): Map<String, AirbyteStateMessage> =
        states
            .groupBy { it.stream.streamDescriptor.name }
            .mapNotNull { (stream, states) ->
                committedStates(states).lastOrNull()?.let { stream to it }
            }
            .toMap()

    private fun committedStates(states: List<AirbyteStateMessage>): List<AirbyteStateMessage> =
        states
            .sortedBy { it.id }
            .withIndex()
            .takeWhile { (i: Int, state: AirbyteStateMessage) ->
                state.id == i + 1 && numRecords(state) == state.sourceStats.recordCount.toInt()
            }
            .map { it.value }

    private fun numRecords(state: AirbyteStateMessage): Int = records.count {
        it.partitionId == state.partitionId && it.stream == state.stream.streamDescriptor.name
    }

    /** Only the records which the committed states cover. */
    fun committedRecords(): List<Record> {
        val partitionIds: Set<String> =
            states
                .groupBy { it.stream.streamDescriptor }
                .values
                .flatMap(::committedStates)
                .map { it.partitionId }
                .toSet()
        return records.filter { it.partitionId in partitionIds }
    }

    fun assertAllCommitted() {
        assertEquals(emptyList<String>(), errors)
        for ((stream, states) in states.groupBy { it.stream.streamDescriptor.name }) {
            assertEquals(
                states.map { it.id }.sorted(),
                committedStates(states).map { it.id },
                "$stream: " +
                    states.map { "${it.additionalProperties} ${it.sourceStats} ${numRecords(it)}" },
            )
        }
        assertEquals(states.size, states.map { it.partitionId }.toSet().size)
        assertEquals(
            emptySet<String>(),
            records.map { it.partitionId }.toSet() - states.map { it.partitionId }.toSet(),
            "records without a state",
        )
    }

    companion object {
        val AirbyteStateMessage.id: Int
            get() = additionalProperties["id"] as Int

        val AirbyteStateMessage.partitionId: String
            get() = additionalProperties["partition_id"] as String

        /** Whichever way a value is sent, or read with JDBC. */
        fun normalize(type: JsonNode, value: Any): Any =
            when {
                type["type"].asText() == "number" ->
                    BigDecimal(value.toString()).stripTrailingZeros()
                type["type"].asText() == "boolean" -> value.toString().toBoolean()
                type["format"]?.asText() == "date-time" ->
                    LocalDateTime.parse(value.toString().replace(' ', 'T'))
                else -> value.toString()
            }
    }
}
