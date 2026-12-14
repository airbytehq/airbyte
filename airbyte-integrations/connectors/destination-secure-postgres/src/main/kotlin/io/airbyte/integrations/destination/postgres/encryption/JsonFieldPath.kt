/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

/** Policy paths extend RFC 6901 with array-only *. The document root is not a column. */
@ConsistentCopyVisibility
data class JsonFieldPath private constructor(val pointer: String, val segments: List<String>) {
    fun isAncestorOf(other: JsonFieldPath): Boolean =
        segments.size <= other.segments.size &&
            segments.zip(other.segments).all { (a, b) -> a == b || a == "*" || b == "*" }

    fun overlaps(other: JsonFieldPath) = isAncestorOf(other) || other.isAncestorOf(this)

    companion object {
        fun parse(pointer: String): JsonFieldPath {
            requireConfig(
                pointer.startsWith('/') && pointer.length <= 2048,
                "Expected a non-root JSON Pointer",
            )
            val segments =
                pointer.substring(1).split('/').map { token ->
                    requireConfig(
                        !Regex("~(?![01])").containsMatchIn(token),
                        "Invalid JSON Pointer escape",
                    )
                    token.replace("~1", "/").replace("~0", "~")
                }
            requireConfig(
                segments.size <= 32 && segments.first() != "*" && segments.none { '\u0000' in it },
                "Unsupported JSON Pointer segment",
            )
            return JsonFieldPath(pointer, segments)
        }
    }
}
