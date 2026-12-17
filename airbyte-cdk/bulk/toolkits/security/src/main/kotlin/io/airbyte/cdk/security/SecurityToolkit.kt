/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import java.util.Properties

/**
 * Identity of the security toolkit on the classpath.
 *
 * A connector gets this toolkit only by listing it in its own build, each release pinned to its own
 * version. [version] tells a connector, and its tests, which release dependency resolution actually
 * selected.
 */
object SecurityToolkit {
    /** Maven coordinates of the toolkit, without the version. */
    const val ARTIFACT: String = "io.airbyte.bulk-cdk:bulk-cdk-toolkit-security"

    private const val PROPERTIES_RESOURCE = "toolkit.properties"

    /** Version of the toolkit, as written into the jar by its build. */
    val version: String by lazy {
        val properties = Properties()
        val resource =
            SecurityToolkit::class.java.getResourceAsStream(PROPERTIES_RESOURCE)
                ?: throw IllegalStateException(
                    "$PROPERTIES_RESOURCE is missing from the $ARTIFACT jar",
                )
        resource.use { properties.load(it) }
        properties.getProperty("version")
            ?: throw IllegalStateException("$PROPERTIES_RESOURCE of $ARTIFACT has no version")
    }
}
