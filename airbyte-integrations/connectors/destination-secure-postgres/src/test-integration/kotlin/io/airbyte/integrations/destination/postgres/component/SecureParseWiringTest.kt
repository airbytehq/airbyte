/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.component

import io.airbyte.cdk.load.dataflow.pipeline.DataFlowStage
import io.airbyte.integrations.destination.postgres.dataflow.SecurePostgresParseStage
import io.micronaut.context.BeanContext
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated

@Isolated
@MicronautTest(environments = ["component"], resolveParameters = false)
class SecureParseWiringTest {
    @jakarta.inject.Inject lateinit var context: BeanContext

    @Test
    fun `named parse resolves exactly one fork bean without opening KMS`() {
        val beans = context.getBeansOfType(DataFlowStage::class.java, Qualifiers.byName("parse"))
        assertEquals(1, beans.size)
        assertTrue(beans.single() is SecurePostgresParseStage)
    }
}
