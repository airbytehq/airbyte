/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.load.command.DestinationCatalog
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class S3V2ConfigurationFactoryTest {
    private val cloud = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    private val selfManaged = emptySet<FeatureFlag>()
    private val catalog = mockk<DestinationCatalog> { every { streams } returns emptyList() }

    private fun make(
        credentialFields: String,
        featureFlags: Set<FeatureFlag>,
    ): S3V2Configuration<*> {
        val json =
            """{$credentialFields "s3_bucket_name": "bucket", "s3_bucket_path": "path",
                "s3_bucket_region": "us-east-1", "format": {"format_type": "JSONL"}}"""
        val spec = ValidatedJsonUtils.parseUnvalidated(json, S3V2Specification::class.java)
        return S3V2ConfigurationFactory(catalog, featureFlags).makeWithoutExceptionHandling(spec)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "",
                """"access_key_id": "", "secret_access_key": "", "role_arn": "",""",
                """"access_key_id": " ", "secret_access_key": " ", "role_arn": " ",""",
                """"access_key_id": "AKIAEXAMPLE",""",
                """"secret_access_key": "secret",""",
            ],
    )
    fun `cloud rejects a configuration without a complete access key or a role`(
        credentialFields: String,
    ) {
        val error = assertThrows<ConfigErrorException> { make(credentialFields, cloud) }

        assertEquals(CLOUD_CREDENTIALS_REQUIRED_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret",""",
                """"role_arn": "arn:aws:iam::123456789012:role/example",""",
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret", "role_arn": "arn:aws:iam::123456789012:role/example",""",
            ],
    )
    fun `cloud accepts an access key or a role`(credentialFields: String) {
        val config = make(credentialFields, cloud)

        assertEquals("bucket", config.s3BucketConfiguration.s3BucketName)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "",
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret",""",
            ],
    )
    fun `self-managed deployments keep every credential mode`(credentialFields: String) {
        val config = make(credentialFields, selfManaged)

        assertNull(config.awsArnRoleConfiguration.roleArn)
    }

    @Test
    fun `self-managed deployments without credential fields reach the client with none`() {
        val config = make("", selfManaged)

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
        assertNull(config.awsArnRoleConfiguration.roleArn)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """"access_key_id": "", "secret_access_key": "",""",
                """"access_key_id": " ", "secret_access_key": " ",""",
                """"access_key_id": "AKIAEXAMPLE",""",
                """"secret_access_key": "secret",""",
            ],
    )
    fun `cloud uses the role when the access key pair is incomplete`(keyFields: String) {
        val config =
            make("""$keyFields "role_arn": "arn:aws:iam::123456789012:role/example",""", cloud)

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
        assertEquals(
            "arn:aws:iam::123456789012:role/example",
            config.awsArnRoleConfiguration.roleArn,
        )
    }

    @Test
    fun `cloud keeps a complete access key pair when a role is also set`() {
        val config =
            make(
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret", "role_arn": "arn:aws:iam::123456789012:role/example",""",
                cloud,
            )

        assertEquals("AKIAEXAMPLE", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret", config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @Test
    fun `self-managed deployments pass the access key fields through unchanged`() {
        val config =
            make(
                """"access_key_id": "", "role_arn": "arn:aws:iam::123456789012:role/example",""",
                selfManaged,
            )

        assertEquals("", config.awsAccessKeyConfiguration.accessKeyId)
    }
}
