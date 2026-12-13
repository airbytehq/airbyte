/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.postgres

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationFactory
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationSpecification
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PostgresSourceCloudSqlIamConfigurationTest {
    @Test
    fun cloudSqlIamDoesNotFallBackToPasswordAuthentication() {
        val spec = PostgresSourceConfigurationSpecification().apply { cloudSqlIamAuth = true }

        val exception =
            assertThrows<ConfigErrorException> {
                PostgresSourceConfigurationFactory().makeWithoutExceptionHandling(spec)
            }
        assertEquals(
            "This connector version does not support Google Cloud SQL IAM authentication. Disable it to use an existing authentication method.",
            exception.message,
        )
    }
}
