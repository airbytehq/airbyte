/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.component.config

import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfiguration
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfigurationFactory
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeSpecification
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import java.nio.file.Files
import java.nio.file.Path

@Requires(env = ["component"])
@Factory
class SnowflakeTestConfigFactory {
    @Singleton
    @Primary
    fun config(): SnowflakeConfiguration {
        val spec =
            Jsons.readValue(
                Files.readString(Path.of("secrets/config_with_auth_staging.json")),
                SnowflakeSpecification::class.java,
            )
        return SnowflakeConfigurationFactory(featureFlags = emptySet())
            .makeWithoutExceptionHandling(spec)
    }
}
