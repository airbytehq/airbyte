/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.config

import io.airbyte.integrations.destination.postgres.spec.PostgresConfigurationFactoryTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.postgresql.Driver
import org.postgresql.PGProperty

internal class PostgresBeanFactoryTest {

    @ParameterizedTest
    @ValueSource(strings = ["d?sslmode=disable", "d&ssl=false", "d#x", "d%41", "d e+f", "d/e"])
    fun databaseNameReachesTheDriverAsTheDatabaseName(database: String) {
        val dataSource =
            PostgresBeanFactory()
                .postgresDataSource(
                    PostgresConfigurationFactoryTest.configuration(database = database),
                    "db.example.com",
                    5432,
                )
        try {
            val parsed = Driver.parseURL(dataSource.jdbcUrl, null)!!
            assertEquals(database, parsed.getProperty(PGProperty.PG_DBNAME.getName()))
            assertFalse(parsed.containsKey(PGProperty.SSL_MODE.getName()))
            assertFalse(parsed.containsKey(PGProperty.SSL.getName()))
        } finally {
            dataSource.close()
        }
    }
}
