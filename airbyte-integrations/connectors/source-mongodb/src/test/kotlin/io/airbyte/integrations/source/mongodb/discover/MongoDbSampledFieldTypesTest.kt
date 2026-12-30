/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.discover

import org.bson.Document
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MongoDbSampledFieldTypesTest {
    @Test
    fun testKeepsLastNonNullTypeAcrossSampledShapes() {
        val types = mutableMapOf<String, MongoDbFieldType>()

        mergeSampledFieldTypes(types, Document("field", "null"))
        mergeSampledFieldTypes(types, Document("field", "string"))
        mergeSampledFieldTypes(types, Document("field", "long"))
        mergeSampledFieldTypes(types, Document("field", "null"))
        mergeSampledFieldTypes(types, Document("otherField", "bool"))

        assertEquals(
            mapOf("field" to MongoDbFieldType.NUMBER, "otherField" to MongoDbFieldType.BOOLEAN),
            types,
        )
    }

    @Test
    fun testNullOnlyFieldUsesString() {
        val types = mutableMapOf<String, MongoDbFieldType>()
        mergeSampledFieldTypes(types, Document("field", "null"))
        mergeSampledFieldTypes(types, Document())

        assertEquals(mapOf("field" to MongoDbFieldType.STRING), types)
    }
}
