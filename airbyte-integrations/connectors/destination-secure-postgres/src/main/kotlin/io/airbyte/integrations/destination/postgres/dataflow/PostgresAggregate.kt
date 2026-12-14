/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.dataflow

import io.airbyte.cdk.load.dataflow.aggregate.Aggregate
import io.airbyte.cdk.load.dataflow.transform.RecordDTO
import io.airbyte.integrations.destination.postgres.write.load.PostgresInsertBuffer

class PostgresAggregate(
    private val buffer: PostgresInsertBuffer,
    private val beforeWrite: (RecordDTO) -> Unit = {},
) : Aggregate {
    override fun accept(record: RecordDTO) {
        beforeWrite(record)
        buffer.accumulate(record.fields)
    }

    override suspend fun flush() {
        buffer.flush()
    }
}
