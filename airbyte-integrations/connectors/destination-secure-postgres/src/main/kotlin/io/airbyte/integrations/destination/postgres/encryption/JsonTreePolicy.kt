/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.JsonNode

/** Bounded visits to selected branches only. * is array-only; indexes never move. */
object JsonTreePolicy {
    const val MAX_MATCHES = 100_000
    const val MAX_VISITS = 1_000_000
    const val MAX_DEPTH = 32

    data class Match(val node: JsonNode, val segments: List<String>) {
        val pointer: String
            get() = "/" + segments.joinToString("/") { EncryptionPolicyResolver.escape(it) }
    }

    class Budget {
        var visits = 0
        var matches = 0

        fun visit() {
            requireConfig(++visits <= MAX_VISITS, "JSON policy traversal limit exceeded")
        }

        fun match() {
            requireConfig(++matches <= MAX_MATCHES, "JSON policy match limit exceeded")
        }
    }

    fun matches(root: JsonNode, path: JsonFieldPath, budget: Budget): Sequence<Match> = sequence {
        suspend fun SequenceScope<Match>.visit(
            node: JsonNode?,
            offset: Int,
            concrete: List<String>,
        ) {
            budget.visit()
            if (node == null || node.isMissingNode) return
            if (offset == path.segments.size) {
                budget.match()
                yield(Match(node, concrete))
                return
            }
            if (node.isNull) return
            val token = path.segments[offset]
            when {
                token == "*" -> {
                    requireConfig(node.isArray, "Wildcard requires an array in the record")
                    node.forEachIndexed { index, child ->
                        visit(child, offset + 1, concrete + index.toString())
                    }
                }
                node.isObject -> visit(node.get(token), offset + 1, concrete + token)
                node.isArray -> {
                    requireConfig(
                        EncryptionPolicyResolver.isIndex(token),
                        "Invalid concrete array index",
                    )
                    val index = token.toInt()
                    if (index < node.size()) visit(node[index], offset + 1, concrete + token)
                }
                else -> requireConfig(false, "Policy traversal encountered a scalar")
            }
        }
        visit(root, 0, emptyList())
    }

    /**
     * Check structure before deep-copy/serialization so deeply nested input cannot exhaust the
     * stack.
     */
    fun checkShape(root: JsonNode) {
        val pending = java.util.ArrayDeque<Pair<JsonNode, Int>>()
        val budget = Budget()
        pending.add(root to 0)
        while (pending.isNotEmpty()) {
            val (node, depth) = pending.removeLast()
            budget.visit()
            requireConfig(depth <= MAX_DEPTH, "JSON nesting limit exceeded")
            if (node.isContainerNode) node.forEach { pending.add(it to depth + 1) }
            requireConfig(pending.size <= MAX_VISITS, "JSON traversal limit exceeded")
        }
    }

    fun type(node: JsonNode): LogicalType =
        when {
            node.isTextual -> LogicalType.STRING
            node.isIntegralNumber -> LogicalType.INTEGER
            node.isNumber -> LogicalType.DECIMAL
            node.isBoolean -> LogicalType.BOOLEAN
            node.isObject || node.isArray -> LogicalType.JSON
            else -> throw io.airbyte.cdk.ConfigErrorException("Unsupported selected JSON value")
        }
}
