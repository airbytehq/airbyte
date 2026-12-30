/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.integrations.source.jdbc

import java.util.Locale

object JdbcDataSourceUtils {
    /**
     * Checks that no custom parameter gives a default parameter a different value. Names match
     * without regard to case, because some JDBC drivers read property names that way.
     *
     * @param customParameters custom connection properties map as specified by each Jdbc source
     * @param defaultParameters connection properties map as specified by each Jdbc source
     * @throws IllegalArgumentException
     */
    @JvmStatic
    fun assertCustomParametersDontOverwriteDefaultParameters(
        customParameters: Map<String, String>,
        defaultParameters: Map<String, String>,
    ) {
        val defaultsByLowercaseName =
            defaultParameters.entries.associateBy { it.key.lowercase(Locale.ROOT) }
        for ((name, value) in customParameters) {
            val default = defaultsByLowercaseName[name.lowercase(Locale.ROOT)]
            require(default == null || default.value == value) {
                "Cannot overwrite default JDBC parameter ${default?.key}"
            }
        }
    }
}
