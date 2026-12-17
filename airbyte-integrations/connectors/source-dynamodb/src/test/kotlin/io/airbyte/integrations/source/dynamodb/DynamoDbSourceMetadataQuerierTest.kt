/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.dynamodb

import io.airbyte.cdk.data.AirbyteSchemaType
import io.airbyte.cdk.data.LeafAirbyteSchemaType
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import software.amazon.awssdk.services.dynamodb.model.AttributeValue

/**
 * The fields discovered from a sample ([DynamoDbSourceMetadataQuerier.fieldsOf]): a DynamoDB `NULL`
 * doesn't replace a value of another type, whatever the scan order.
 */
class DynamoDbSourceMetadataQuerierTest {

    private fun n(text: String): AttributeValue = AttributeValue.fromN(text)

    private fun s(text: String): AttributeValue = AttributeValue.fromS(text)

    private val nul: AttributeValue = AttributeValue.fromNul(true)

    private fun typesOf(items: List<Map<String, AttributeValue>>): Map<String, AirbyteSchemaType> =
        DynamoDbSourceMetadataQuerier.fieldsOf(items).associate {
            it.id to it.type.airbyteSchemaType
        }

    /**
     * A single-table design: one item type holds `amount` as a number, another as a DynamoDB
     * `NULL`. The attribute is an integer whichever item is scanned last.
     */
    @Test
    fun testNullDoesNotReplaceANumberInEitherOrder() {
        val withNumber: Map<String, AttributeValue> =
            mapOf("pk" to s("p1"), "sk" to s("a"), "amount" to n("42"))
        val withNull: Map<String, AttributeValue> =
            mapOf("pk" to s("p1"), "sk" to s("b"), "amount" to nul)
        for (items in listOf(listOf(withNumber, withNull), listOf(withNull, withNumber))) {
            Assertions.assertEquals(
                LeafAirbyteSchemaType.INTEGER,
                typesOf(items)["amount"],
                items.toString(),
            )
        }
    }

    @Test
    fun testAttributeNullInEverySampledItemIsNull() {
        Assertions.assertEquals(
            LeafAirbyteSchemaType.NULL,
            typesOf(listOf(mapOf("a" to nul), mapOf("a" to nul)))["a"],
        )
    }

    /** Only `NULL` is skipped: between two other types the last item still wins. */
    @Test
    fun testOtherTypesKeepTheLastSampledValue() {
        Assertions.assertEquals(
            LeafAirbyteSchemaType.INTEGER,
            typesOf(
                listOf(mapOf("a" to s("text")), mapOf("a" to n("100")), mapOf("a" to nul)),
            )["a"],
        )
        Assertions.assertEquals(
            LeafAirbyteSchemaType.STRING,
            typesOf(listOf(mapOf("a" to n("100")), mapOf("a" to s("text"))))["a"],
        )
    }

    /** Missing attributes don't count, and the fields keep the order of first appearance. */
    @Test
    fun testFieldsInOrderOfFirstAppearance() {
        val fields =
            DynamoDbSourceMetadataQuerier.fieldsOf(
                listOf(
                    mapOf("id" to s("1"), "b" to n("1")),
                    mapOf("id" to s("2"), "a" to s("x")),
                    mapOf("id" to s("3")),
                ),
            )
        Assertions.assertEquals(listOf("id", "b", "a"), fields.map { it.id })
    }
}
