/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.mysql.typing_deduping

import io.airbyte.integrations.base.destination.typing_deduping.AirbyteProtocolType
import io.airbyte.integrations.base.destination.typing_deduping.ColumnId
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

internal class MysqlSqlGeneratorTest {
    @Test
    fun testStringExtractionKeepsLongValues() {
        val column = ColumnId("col", "col", "col")
        val select =
            MysqlSqlGenerator()
                .selectFromRawTable(
                    "namespace",
                    "table",
                    linkedMapOf(column to AirbyteProtocolType.STRING),
                    emptyMap(),
                    DSL.noCondition(),
                    false,
                )

        val sql = DSL.using(SQLDialect.MYSQL).render(select)

        // JSON_VALUE returns VARCHAR(512) by default, which silently truncates longer
        // strings to NULL. JSON_UNQUOTE has no such limit.
        Assertions.assertFalse(sql.contains("JSON_VALUE"))
        Assertions.assertTrue(sql.contains("JSON_UNQUOTE"))
        // JSON null must still be converted to SQL null.
        Assertions.assertTrue(sql.contains("JSON_TYPE"))
    }
}
