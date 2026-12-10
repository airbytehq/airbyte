/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.catalog

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider

class GlueCredentialsProviderTest {
    @Test
    fun `static mode returns the configured key pair`() {
        val provider =
            GlueCredentialsProvider.create(
                mapOf(
                    AWS_CREDENTIALS_MODE to AWS_CREDENTIALS_MODE_STATIC_CREDS,
                    ACCESS_KEY_ID to "access-key",
                    SECRET_ACCESS_KEY to "secret-key",
                ),
            )

        val credentials = provider.resolveCredentials()
        assertEquals("access-key", credentials.accessKeyId())
        assertEquals("secret-key", credentials.secretAccessKey())
    }

    @ParameterizedTest(name = "access key [{0}], secret key [{1}]")
    @CsvSource(",", "access-key,", ",secret-key")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    fun `static mode without a complete key pair is rejected`(
        accessKeyId: String?,
        secretAccessKey: String?,
    ) {
        val properties =
            listOfNotNull(
                    AWS_CREDENTIALS_MODE to AWS_CREDENTIALS_MODE_STATIC_CREDS,
                    accessKeyId?.let { ACCESS_KEY_ID to it },
                    secretAccessKey?.let { SECRET_ACCESS_KEY to it },
                )
                .toMap()

        // Credentials that the default chain would find if the provider used it.
        withDefaultChainCredentials {
            assertThrows<IllegalArgumentException> { GlueCredentialsProvider.create(properties) }
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    fun `default chain mode resolves the credentials of the environment`() {
        withDefaultChainCredentials {
            val provider =
                GlueCredentialsProvider.create(
                    mapOf(AWS_CREDENTIALS_MODE to AWS_CREDENTIALS_MODE_DEFAULT_CHAIN),
                )

            assertEquals(ENVIRONMENT_ACCESS_KEY, provider.resolveCredentials().accessKeyId())
        }
    }

    @Test
    fun `an unknown mode is rejected`() {
        assertThrows<IllegalArgumentException> {
            GlueCredentialsProvider.create(mapOf(AWS_CREDENTIALS_MODE to "other"))
        }
    }

    @ParameterizedTest
    @CsvSource(nullValues = ["null"], value = ["key, secret", "null, null", "'', ''"])
    fun `assume role mode builds an STS provider with or without access keys`(
        accessKey: String?,
        secretKey: String?,
    ) {
        val properties = buildMap {
            put(AWS_CREDENTIALS_MODE, AWS_CREDENTIALS_MODE_ASSUME_ROLE)
            put(ASSUME_ROLE_ARN, "arn:aws:iam::123456789012:role/test")
            put(ASSUME_ROLE_REGION, "us-east-1")
            accessKey?.let { put(ACCESS_KEY_ID, it) }
            secretKey?.let { put(SECRET_ACCESS_KEY, it) }
        }
        val provider = GlueCredentialsProvider.create(properties) as GlueCredentialsProvider
        assertInstanceOf(StsAssumeRoleCredentialsProvider::class.java, provider.delegate).close()
    }

    /** The AWS default chain reads these system properties first, without a network call. */
    private fun withDefaultChainCredentials(block: () -> Unit) {
        System.setProperty("aws.accessKeyId", ENVIRONMENT_ACCESS_KEY)
        System.setProperty("aws.secretAccessKey", "environment-secret-key")
        try {
            block()
        } finally {
            System.clearProperty("aws.accessKeyId")
            System.clearProperty("aws.secretAccessKey")
        }
    }

    companion object {
        private const val ENVIRONMENT_ACCESS_KEY = "environment-access-key"
    }
}
