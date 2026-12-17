/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import org.junit.jupiter.api.Assertions.assertTrue

/** Assertions for the tests of a connector that uses the security toolkit. */
object SecurityToolkitAssertions {
    /**
     * Fails unless the toolkit on the test classpath is version [minimum] or newer.
     *
     * A connector test calls this with the version the connector needs, so that a build which
     * resolves an older toolkit fails in the test and not in production.
     */
    fun assertVersionAtLeast(minimum: String) {
        assertTrue(isAtLeast(SecurityToolkit.version, minimum)) {
            "${SecurityToolkit.ARTIFACT} is ${SecurityToolkit.version}, expected $minimum or newer"
        }
    }

    /** True if [version] is [minimum] or newer; both are dot-separated numbers such as `1.2.3`. */
    fun isAtLeast(
        version: String,
        minimum: String,
    ): Boolean {
        val actualParts = parse(version)
        val minimumParts = parse(minimum)
        for (index in 0 until maxOf(actualParts.size, minimumParts.size)) {
            val actual = actualParts.getOrElse(index) { 0 }
            val expected = minimumParts.getOrElse(index) { 0 }
            if (actual != expected) {
                return actual > expected
            }
        }
        return true
    }

    private fun parse(version: String): List<Int> =
        version.split('.').map {
            it.toIntOrNull() ?: throw IllegalArgumentException("'$version' is not a version")
        }
}
