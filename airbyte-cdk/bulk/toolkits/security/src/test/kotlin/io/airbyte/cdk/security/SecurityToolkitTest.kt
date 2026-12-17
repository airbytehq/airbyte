/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.opentest4j.AssertionFailedError

class SecurityToolkitTest {
    @Test
    fun versionIsTheOneTheBuildDeclares() {
        // The build passes the content of version.properties to the test JVM.
        assertEquals(System.getProperty(EXPECTED_VERSION_PROPERTY), SecurityToolkit.version)
    }

    @Test
    fun fixtureAcceptsTheCurrentVersionAndOlderOnes() {
        SecurityToolkitAssertions.assertVersionAtLeast(SecurityToolkit.version)
        SecurityToolkitAssertions.assertVersionAtLeast("0.0.1")
    }

    @Test
    fun fixtureRefusesANewerVersion() {
        assertThrows(AssertionFailedError::class.java) {
            SecurityToolkitAssertions.assertVersionAtLeast("999.0.0")
        }
    }

    @Test
    fun versionsCompareByNumberNotByText() {
        assertEquals(true, SecurityToolkitAssertions.isAtLeast("0.10.0", "0.9.9"))
        assertEquals(true, SecurityToolkitAssertions.isAtLeast("1.0.0", "1.0.0"))
        assertEquals(false, SecurityToolkitAssertions.isAtLeast("1.2.9", "1.10.0"))
    }

    companion object {
        const val EXPECTED_VERSION_PROPERTY = "securityToolkit.expectedVersion"
    }
}
