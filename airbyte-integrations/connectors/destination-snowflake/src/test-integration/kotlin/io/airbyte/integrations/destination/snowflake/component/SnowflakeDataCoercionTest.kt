/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.component

import io.airbyte.cdk.load.component.DataCoercionDateFixtures
import io.airbyte.cdk.load.component.DataCoercionIntegerFixtures
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.LARGEST_NEGATIVE_FLOAT32
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.LARGEST_NEGATIVE_FLOAT64
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.LARGEST_POSITIVE_FLOAT32
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.LARGEST_POSITIVE_FLOAT64
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.NEGATIVE_HIGH_PRECISION_FLOAT
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.POSITIVE_HIGH_PRECISION_FLOAT
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.SMALLEST_NEGATIVE_FLOAT32
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.SMALLEST_NEGATIVE_FLOAT64
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.SMALLEST_POSITIVE_FLOAT32
import io.airbyte.cdk.load.component.DataCoercionNumberFixtures.SMALLEST_POSITIVE_FLOAT64
import io.airbyte.cdk.load.component.DataCoercionStringFixtures
import io.airbyte.cdk.load.component.DataCoercionStringFixtures.EMPTY_STRING
import io.airbyte.cdk.load.component.DataCoercionSuite
import io.airbyte.cdk.load.component.DataCoercionTimestampNtzFixtures
import io.airbyte.cdk.load.component.DataCoercionTimestampTzFixtures
import io.airbyte.cdk.load.component.OUT_OF_RANGE_TIMESTAMP
import io.airbyte.cdk.load.component.TableOperationsClient
import io.airbyte.cdk.load.component.TableOperationsTestHarness
import io.airbyte.cdk.load.component.TestTableOperationsClient
import io.airbyte.cdk.load.component.toArgs
import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.FieldType
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.StringType
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.dataflow.transform.ValueCoercer
import io.airbyte.cdk.load.schema.TableSchemaFactory
import io.airbyte.cdk.load.util.UUIDGenerator
import io.airbyte.integrations.destination.snowflake.client.SnowflakeAirbyteClient
import io.airbyte.integrations.destination.snowflake.component.config.SnowflakeComponentTestFixtures
import io.airbyte.integrations.destination.snowflake.component.config.SnowflakeTestTableOperationsClient
import io.airbyte.integrations.destination.snowflake.schema.SnowflakeColumnManager
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfiguration
import io.airbyte.integrations.destination.snowflake.sql.SnowflakeDirectLoadSqlGenerator
import io.airbyte.integrations.destination.snowflake.write.load.SnowflakeSchemaRecordFormatter
import io.airbyte.protocol.models.v0.AirbyteRecordMessageMetaChange.Reason
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDateTime
import javax.sql.DataSource
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

@MicronautTest(environments = ["component"], resolveParameters = false)
@Execution(ExecutionMode.CONCURRENT)
class SnowflakeDataCoercionTest(
    override val coercer: ValueCoercer,
    override val opsClient: TableOperationsClient,
    override val testClient: TestTableOperationsClient,
    override val schemaFactory: TableSchemaFactory,
    private val dataSource: DataSource,
    private val snowflakeConfiguration: SnowflakeConfiguration,
    private val columnManager: SnowflakeColumnManager,
) : DataCoercionSuite {
    override val columnNameMapping = SnowflakeComponentTestFixtures.testMapping
    override val airbyteMetaColumnMapping = SnowflakeComponentTestFixtures.airbyteMetaColumnMapping

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#integers",
    )
    override fun `handle integer values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle integer values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#numbers",
    )
    override fun `handle number values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle number values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#timestampTz",
    )
    override fun `handle timestamptz values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle timestamptz values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#timestampNtz",
    )
    override fun `handle timestampntz values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle timestampntz values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionTimeTzFixtures#timetz")
    override fun `handle timetz values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle timetz values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionTimeNtzFixtures#timentz")
    override fun `handle timentz values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle timentz values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#date",
    )
    override fun `handle date values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle date values`(inputValue, expectedValue, expectedChangeReason)
    }

    @Test
    fun `handle boolean values`() {
        super.`handle bool values`(expectedValue = true)
    }

    @ParameterizedTest
    @MethodSource(
        "io.airbyte.integrations.destination.snowflake.component.SnowflakeDataCoercionTest#string",
    )
    override fun `handle string values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle string values`(inputValue, expectedValue, expectedChangeReason)
    }

    @Test
    fun `trim leading and trailing whitespace in string values by default`() = runTest {
        harness.testValueCoercion(
            coercer,
            columnNameMapping,
            FieldType(StringType, nullable = true),
            StringValue(" hello   "),
            "hello",
            null,
        )
    }

    @Test
    fun `preserve leading and trailing whitespace in string values when trim space is disabled`() =
        runTest {
            harnessWith(snowflakeConfiguration.copy(trimSpace = false))
                .testValueCoercion(
                    coercer,
                    columnNameMapping,
                    FieldType(StringType, nullable = true),
                    StringValue(" hello   "),
                    " hello   ",
                    null,
                )
        }

    @Test
    fun `load empty string values as null by default`() = runTest {
        harness.testValueCoercion(
            coercer,
            columnNameMapping,
            FieldType(StringType, nullable = true),
            StringValue(""),
            null,
            null,
        )
    }

    @Test
    fun `preserve empty string values when preserve empty strings is enabled`() = runTest {
        harnessWith(snowflakeConfiguration.copy(preserveEmptyStrings = true))
            .testValueCoercion(
                coercer,
                columnNameMapping,
                FieldType(StringType, nullable = true),
                StringValue(""),
                "",
                null,
            )
    }

    @Test
    fun `load null values as null when preserve empty strings is enabled`() = runTest {
        harnessWith(snowflakeConfiguration.copy(preserveEmptyStrings = true))
            .testValueCoercion(
                coercer,
                columnNameMapping,
                FieldType(StringType, nullable = true),
                NullValue,
                null,
                null,
            )
    }

    @Test
    fun `preserve backslash N string values when preserve empty strings is enabled`() = runTest {
        harnessWith(snowflakeConfiguration.copy(preserveEmptyStrings = true))
            .testValueCoercion(
                coercer,
                columnNameMapping,
                FieldType(StringType, nullable = true),
                StringValue("\\N"),
                "\\N",
                null,
            )
    }

    private fun harnessWith(config: SnowflakeConfiguration): TableOperationsTestHarness {
        val sqlGenerator =
            SnowflakeDirectLoadSqlGenerator(
                uuidGenerator = UUIDGenerator(),
                config = config,
                columnManager = columnManager,
            )
        val client =
            SnowflakeAirbyteClient(
                dataSource = dataSource,
                sqlGenerator = sqlGenerator,
                snowflakeConfiguration = config,
                columnManager = columnManager,
                metaColumnRepairEnabled = false,
            )
        val testClient =
            SnowflakeTestTableOperationsClient(
                client = client,
                dataSource = dataSource,
                sqlGenerator = sqlGenerator,
                snowflakeConfiguration = config,
                columnManager = columnManager,
                snowflakeRecordFormatter =
                    SnowflakeSchemaRecordFormatter(config.preserveEmptyStrings),
            )
        return TableOperationsTestHarness(
            client,
            testClient,
            schemaFactory,
            airbyteMetaColumnMapping,
        )
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionObjectFixtures#objects")
    override fun `handle object values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle object values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionObjectFixtures#objects")
    override fun `handle empty object values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle empty object values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionObjectFixtures#objects")
    override fun `handle schemaless object values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle schemaless object values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionArrayFixtures#arrays")
    override fun `handle array values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle array values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionArrayFixtures#arrays")
    override fun `handle schemaless array values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle schemaless array values`(inputValue, expectedValue, expectedChangeReason)
    }

    /**
     * We don't have special handling for legacy unions, so don't bother implementing
     * [`handle legacy union values`].
     */
    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionUnionFixtures#unions")
    override fun `handle union values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle union values`(inputValue, expectedValue, expectedChangeReason)
    }

    @ParameterizedTest
    @MethodSource("io.airbyte.cdk.load.component.DataCoercionUnknownFixtures#unknowns")
    override fun `handle unknown values`(
        inputValue: AirbyteValue,
        expectedValue: Any?,
        expectedChangeReason: Reason?,
    ) {
        super.`handle unknown values`(inputValue, expectedValue, expectedChangeReason)
    }

    companion object {
        /**
         * Snowflake does two interesting things when querying a `NUMERIC(38, 0)` column:
         * 1. Most values are returned as BigDecimal, rather than BigInteger
         * 2. Values within the `Long` range are returned as Long
         *
         * Otherwise, it's a totally standard NUMERIC(38, 0) column, so we can just modify the
         * numeric38_0 fixture.
         */
        @JvmStatic
        fun integers() =
            DataCoercionIntegerFixtures.numeric38_0
                .map {
                    it.copy(
                        outputValue =
                            (it.outputValue as BigInteger?)?.let {
                                try {
                                    // try to convert to long
                                    it.longValueExact()
                                } catch (_: Exception) {
                                    // if we can't (probably because the value is too large),
                                    // convert to bigdecimal
                                    it.toBigDecimal()
                                }
                            },
                    )
                }
                .toArgs()

        @JvmStatic
        fun numbers() =
            // for historical reasons, we use snowflake's FLOAT data type, which is a float64
            DataCoercionNumberFixtures.float64
                .map {
                    when (it.name) {
                        // Snowflake rounds off floats in weird ways, most of which we don't track
                        // in the value coercer. E.g.:
                        // 1.7976931348623157e308 (Double.MAX_VALUE)
                        // 1.79769313486232e308 (value read back from Snowflake)
                        // Note that snowflake's value is rounded up, so it isn't actually
                        // representable as a java double (BigDecimal(it).toDouble() => Infinity)
                        // so we have to convert to bigdecimal.
                        LARGEST_POSITIVE_FLOAT64 ->
                            it.copy(
                                outputValue = BigDecimal("1.79769313486232e308"),
                                changeReason = null,
                            )
                        LARGEST_NEGATIVE_FLOAT64 ->
                            it.copy(
                                outputValue = BigDecimal("-1.79769313486232e308"),
                                changeReason = null,
                            )
                        // 1234567890.1234567 -> 1234567890.12346
                        // this one preserves the DESTINATION_FIELD_SIZE_LIMITATION reason,
                        // because the coercer correctly detects that the input value has too much
                        // precision for a java double
                        POSITIVE_HIGH_PRECISION_FLOAT ->
                            it.copy(outputValue = BigDecimal("1234567890.12346"))
                        NEGATIVE_HIGH_PRECISION_FLOAT ->
                            it.copy(outputValue = BigDecimal("-1234567890.12346"))
                        // 1.401298464324817E-45 -> 1.401298464E-45
                        SMALLEST_POSITIVE_FLOAT32 ->
                            it.copy(
                                outputValue = BigDecimal("1.401298464E-45"),
                                changeReason = null,
                            )
                        SMALLEST_NEGATIVE_FLOAT32 ->
                            it.copy(
                                outputValue = BigDecimal("-1.401298464E-45"),
                                changeReason = null,
                            )
                        // 3.4028234663852886E+38 -> 3.40282346638529E+38
                        LARGEST_POSITIVE_FLOAT32 ->
                            it.copy(
                                outputValue = BigDecimal("3.40282346638529E+38"),
                                changeReason = null,
                            )
                        LARGEST_NEGATIVE_FLOAT32 ->
                            it.copy(
                                outputValue = BigDecimal("-3.40282346638529E+38"),
                                changeReason = null,
                            )
                        // 4.9E-324 -> 4.940656458E-324
                        // (this looks like snowflake is basically doing BigDecimal(4.9e-324) rather
                        // than BigDecimal.valueOf(), but that doesn't really explain the other
                        // rounding behaviors)
                        SMALLEST_POSITIVE_FLOAT64 ->
                            it.copy(
                                outputValue = BigDecimal("4.940656458E-324"),
                                changeReason = null,
                            )
                        SMALLEST_NEGATIVE_FLOAT64 ->
                            it.copy(
                                outputValue = BigDecimal("-4.940656458E-324"),
                                changeReason = null,
                            )
                        // convert to bigdecimal + kill unnecessary decimal points (e.g. use `1`
                        // instead of `1.0`) but otherwise leave the value unchanged
                        else ->
                            it.copy(
                                outputValue =
                                    (it.outputValue as Double?)?.let {
                                        BigDecimal.valueOf(it).stripTrailingZeros()
                                    },
                            )
                    }
                }
                .toArgs()

        @JvmStatic
        fun timestampTz() =
            DataCoercionTimestampTzFixtures.commonWarehouse
                // our ValueCoercer doesn't actually validate timestamps being in-bounds yet
                // (https://github.com/airbytehq/airbyte-internal-issues/issues/15484)
                .filter { it.name != OUT_OF_RANGE_TIMESTAMP }
                .toArgs()

        @JvmStatic
        fun timestampNtz() =
            DataCoercionTimestampNtzFixtures.commonWarehouse
                // our ValueCoercer doesn't actually validate timestamps being in-bounds yet
                // (https://github.com/airbytehq/airbyte-internal-issues/issues/15484)
                .filter { it.name != OUT_OF_RANGE_TIMESTAMP }
                .map { fixture ->
                    fixture.copy(
                        outputValue =
                            fixture.outputValue?.let { LocalDateTime.parse(it as String) },
                    )
                }
                .toArgs()

        @JvmStatic
        fun date() =
            DataCoercionDateFixtures.commonWarehouse
                // Snowflake doesn't actually document limits on the range of dates it supports.
                // Empirically, 275760-09-13 seems to be the max valid date in a
                // `select cast('<str>' as date)` query,
                // but we're somehow able to programmatically insert dates beyond that value.
                // So let's just not test this.
                .filter { it.name != OUT_OF_RANGE_TIMESTAMP }
                .toArgs()

        @JvmStatic
        fun string() =
            DataCoercionStringFixtures.strings
                // https://github.com/airbytehq/airbyte-internal-issues/issues/15484
                .filter { it.name != EMPTY_STRING }
                .toArgs()
    }
}
