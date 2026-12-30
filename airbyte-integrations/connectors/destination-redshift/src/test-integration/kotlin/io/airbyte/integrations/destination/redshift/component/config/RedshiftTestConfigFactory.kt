/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redshift.component.config

import io.airbyte.cdk.load.table.DefaultTempTableNameGenerator
import io.airbyte.cdk.load.table.TempTableNameGenerator
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.destination.redshift.config.RedshiftConfiguration
import io.airbyte.integrations.destination.redshift.config.RedshiftConfigurationFactory
import io.airbyte.integrations.destination.redshift.config.RedshiftSpecification
import io.airbyte.integrations.destination.redshift.write.CONFIG_PATH
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import java.nio.file.Files
import java.nio.file.Path

@Requires(env = ["component"])
@Factory
class RedshiftTestConfigFactory {
    @Singleton
    @Primary
    fun config(): RedshiftConfiguration {
        val spec =
            Jsons.readValue(
                Files.readString(Path.of(CONFIG_PATH)),
                RedshiftSpecification::class.java,
            )
        return RedshiftConfigurationFactory(featureFlags = emptySet())
            .makeWithoutExceptionHandling(spec)
    }

    /**
     * Explicit bean to avoid Micronaut trying to inject Kotlin default constructor args
     * (Int/String) as beans, which causes NPE at runtime.
     */
    @Singleton
    @Primary
    fun tempTableNameGenerator(): TempTableNameGenerator = DefaultTempTableNameGenerator()
}
