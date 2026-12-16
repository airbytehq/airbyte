/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.load.file.s3

import io.airbyte.cdk.load.command.aws.ACCESS_KEY_PROPERTY
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfigurationProvider
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfigurationProvider
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.command.aws.EXTERNAL_ID_PROPERTY
import io.airbyte.cdk.load.command.aws.SECRET_KEY_PROPERTY
import io.airbyte.cdk.load.command.s3.S3BucketConfigurationProvider
import io.micronaut.context.ApplicationContext
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class S3ClientFactoryTest {
    @ParameterizedTest
    @CsvSource(
        "CLOUD, , true",
        ", CLOUD, true",
        "' cloud ', OSS, true",
        "CORE, ' cloud ', true",
        "CORE, OSS, false",
        ", , false",
    )
    fun `either environment flag can enforce Cloud mode`(
        edition: String?,
        deploymentMode: String?,
        expected: Boolean,
    ) {
        val factory = S3ClientFactory(mockk(), mockk(), mockk(), assumeRoleCredentials = null)

        assertEquals(expected, factory.isCloud(edition, deploymentMode))
    }

    @Test
    fun `passes the external ID to STS without bootstrap keys`() {
        ApplicationContext.run(
                mapOf(
                    ACCESS_KEY_PROPERTY to "",
                    SECRET_KEY_PROPERTY to "",
                    EXTERNAL_ID_PROPERTY to "test-external-id",
                ),
            )
            .use { context ->
                context.registerSingleton(
                    AWSAccessKeyConfigurationProvider::class.java,
                    mockk<AWSAccessKeyConfigurationProvider>(),
                )
                context.registerSingleton(
                    AWSArnRoleConfigurationProvider::class.java,
                    mockk<AWSArnRoleConfigurationProvider>(),
                )
                context.registerSingleton(
                    S3BucketConfigurationProvider::class.java,
                    mockk<S3BucketConfigurationProvider>(),
                )
                assertFalse(context.containsBean(AwsAssumeRoleCredentials::class.java))

                val factory = context.getBean(S3ClientFactory::class.java)
                val params = factory.assumeRoleParameters("arn:aws:iam::123456789012:role/example")

                assertEquals("test-external-id", params.externalId)
            }
    }
}
