/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_data_lake.catalog

import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider

internal class GlueCredentialsProviderTest {

    private fun propertiesFor(
        mode: String,
        accessKey: String?,
        secretKey: String?,
    ): Map<String, String> = buildMap {
        put(AWS_CREDENTIALS_MODE, mode)
        accessKey?.let { put(ACCESS_KEY_ID, it) }
        secretKey?.let { put(SECRET_ACCESS_KEY, it) }
        if (mode == AWS_CREDENTIALS_MODE_ASSUME_ROLE) {
            put(ASSUME_ROLE_ARN, "arn:aws:iam::123456789012:role/test")
            put(ASSUME_ROLE_REGION, "us-east-1")
        }
    }

    private fun delegateOf(properties: Map<String, String>) =
        (GlueCredentialsProvider.create(properties) as GlueCredentialsProvider).delegate

    @Test
    fun `static creds mode uses the access keys`() {
        val credentials =
            GlueCredentialsProvider.create(
                    propertiesFor(AWS_CREDENTIALS_MODE_STATIC_CREDS, "key", "secret"),
                )
                .resolveCredentials()

        Assertions.assertEquals("key", credentials.accessKeyId())
        Assertions.assertEquals("secret", credentials.secretAccessKey())
    }

    @ParameterizedTest
    @CsvSource(
        nullValues = ["null"],
        value = ["null, null", "'', ''", "' ', ' '", "key, null", "key, ''", "null, secret"],
    )
    fun `static creds mode uses the default credentials chain when an access key is missing or blank`(
        accessKey: String?,
        secretKey: String?,
    ) {
        Assertions.assertInstanceOf(
            DefaultCredentialsProvider::class.java,
            delegateOf(propertiesFor(AWS_CREDENTIALS_MODE_STATIC_CREDS, accessKey, secretKey)),
        )
    }

    // Assume role mode picks the STS client's credentials with the same logic as static creds
    // mode, which the tests above cover. Building the provider used to fail when the keys were
    // missing or blank.
    @ParameterizedTest
    @CsvSource(nullValues = ["null"], value = ["key, secret", "null, null", "'', ''"])
    fun `assume role mode builds an STS provider with or without access keys`(
        accessKey: String?,
        secretKey: String?,
    ) {
        Assertions.assertInstanceOf(
            StsAssumeRoleCredentialsProvider::class.java,
            delegateOf(propertiesFor(AWS_CREDENTIALS_MODE_ASSUME_ROLE, accessKey, secretKey)),
        )
    }

    @Test
    fun `unknown mode raises a descriptive error`() {
        val error =
            assertThrows<IllegalArgumentException> {
                GlueCredentialsProvider.create(mapOf(AWS_CREDENTIALS_MODE to "bogus"))
            }
        Assertions.assertTrue(error.message!!.contains("bogus"))
    }
}
