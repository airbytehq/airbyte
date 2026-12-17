/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import java.util.Base64

/**
 * One `-----BEGIN <label>-----` block of pasted content.
 *
 * Nothing here is ever logged or put in a message; the class has no `toString()` of its own.
 */
internal class PemBlock(
    /** The text between `BEGIN ` and the dashes, for example `CERTIFICATE`. */
    val label: String,
    /** The text between the previous block, or the start of the content, and this block. */
    val textBefore: String,
    /** The `Name: value` lines of the block. Only keys encrypted by OpenSSL have them. */
    val headers: List<String>,
    /** The base64 text of the block, without white space. */
    val base64: String,
    /** False when the content ends before the `END` line of the block. */
    val complete: Boolean,
) {
    /** The bytes of the block, or null when the block is not complete or not base64. */
    fun decode(): ByteArray? {
        if (!complete || base64.isEmpty()) return null
        return try {
            Base64.getDecoder().decode(base64)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** The block as PEM text with one item per line and 64 characters per base64 line. */
    fun normalized(): String = buildString {
        append("-----BEGIN ").append(label).append("-----\n")
        headers.forEach { append(it).append('\n') }
        if (headers.isNotEmpty()) append('\n')
        base64.chunked(LINE_LENGTH).forEach { append(it).append('\n') }
        append("-----END ").append(label).append("-----\n")
    }

    private companion object {
        const val LINE_LENGTH = 64
    }
}

/** The blocks of pasted content in order, and the text after the last block. */
internal class PemText(val blocks: List<PemBlock>, val textAfter: String)

/**
 * Splits pasted content into PEM blocks.
 *
 * The scanner looks for the `BEGIN` and `END` marker lines and does not depend on how the content
 * is broken into lines: Windows line ends, indented lines, blank lines, and content whose line
 * breaks were replaced by spaces all give the same blocks. For the header lines of a block this
 * holds for the two headers of a key that OpenSSL encrypted, `Proc-Type` and `DEK-Info`: they are
 * found wherever they stand in a line. A line with another `Name: value` header is a header as a
 * whole.
 */
internal object PemBlocks {
    private val BEGIN = Regex("-----BEGIN ([A-Z0-9][A-Z0-9 ]*)-----")

    /** A marker line as the scanner reads it. */
    private val MARKER = Regex("-----(BEGIN|END)\\b")

    /**
     * What a person sees as a marker line: also with a dash too few or too many and in any case.
     */
    private val MARKER_LIKE = Regex("-{4,}(BEGIN|END)\\b", RegexOption.IGNORE_CASE)

    /** A header of an encrypted key with its value, which has no white space. */
    private val KNOWN_HEADER = Regex("(Proc-Type|DEK-Info):[ \\t]*(\\S+)")

    fun scan(content: String): PemText {
        val blocks = mutableListOf<PemBlock>()
        var position = 0
        while (true) {
            val begin = BEGIN.find(content, position) ?: break
            val label = begin.groupValues[1]
            val endMarker = "-----END $label-----"
            val bodyStart = begin.range.last + 1
            val end = content.indexOf(endMarker, bodyStart)
            val complete = end >= 0
            val body = content.substring(bodyStart, if (complete) end else content.length)
            val headers = mutableListOf<String>()
            val base64Lines = mutableListOf<String>()
            for (line in body.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                when {
                    ':' !in line -> base64Lines += line
                    KNOWN_HEADER.containsMatchIn(line) -> {
                        KNOWN_HEADER.findAll(line).forEach {
                            headers += "${it.groupValues[1]}: ${it.groupValues[2]}"
                        }
                        base64Lines += KNOWN_HEADER.replace(line, " ")
                    }
                    else -> headers += line
                }
            }
            blocks +=
                PemBlock(
                    label = label,
                    textBefore = content.substring(position, begin.range.first),
                    headers = headers,
                    base64 = base64Lines.joinToString("").filterNot { it.isWhitespace() },
                    complete = complete,
                )
            position = if (complete) end + endMarker.length else content.length
        }
        return PemText(blocks, content.substring(position))
    }

    /** True when [text] has a `BEGIN` or `END` marker, so it is more than a comment. */
    fun hasMarker(text: String): Boolean = MARKER.containsMatchIn(text)

    /**
     * True when [text] has a `BEGIN` or `END` marker or what is left of one: with four dashes or
     * more in front of the word, in upper or lower case. Such text is a block that the scanner
     * cannot read, not a comment.
     */
    fun hasMarkerLike(text: String): Boolean = MARKER_LIKE.containsMatchIn(text)
}
