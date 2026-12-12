/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.command.ValidatedJsonUtils
import io.airbyte.cdk.load.command.DestinationCatalog
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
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
        specClass: Class<out S3V2Specification> = S3V2SpecificationOss::class.java,
        assumeRoleCredentials: AwsAssumeRoleCredentials? = VALID_ASSUME_ROLE_CREDENTIALS,
    ): S3V2Configuration<*> {
        val json =
            """{$credentialFields "s3_bucket_name": "bucket", "s3_bucket_path": "path",
                "s3_bucket_region": "us-east-1", "format": {"format_type": "JSONL"}}"""
        val spec = ValidatedJsonUtils.parseUnvalidated(json, specClass)
        return S3V2ConfigurationFactory(catalog, featureFlags, assumeRoleCredentials)
            .makeWithoutExceptionHandling(spec)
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
    fun `cloud rejects a legacy configuration without a complete access key or a role`(
        credentialFields: String,
    ) {
        val error =
            assertThrows<ConfigErrorException> {
                make(credentialFields, cloud, S3V2SpecificationCloud::class.java)
            }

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
    fun `cloud accepts a legacy access key or role`(credentialFields: String) {
        val config = make(credentialFields, cloud, S3V2SpecificationCloud::class.java)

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
    fun `self-managed deployments keep every legacy credential mode`(credentialFields: String) {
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
    fun `cloud uses the legacy role when the legacy access key pair is incomplete`(
        keyFields: String,
    ) {
        val config =
            make(
                """$keyFields "role_arn": "arn:aws:iam::123456789012:role/example",""",
                cloud,
                S3V2SpecificationCloud::class.java,
            )

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
        assertEquals(
            "arn:aws:iam::123456789012:role/example",
            config.awsArnRoleConfiguration.roleArn,
        )
    }

    @Test
    fun `cloud keeps a legacy complete access key pair when a legacy role is also set`() {
        val config =
            make(
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret", "role_arn": "arn:aws:iam::123456789012:role/example",""",
                cloud,
                S3V2SpecificationCloud::class.java,
            )

        assertEquals("AKIAEXAMPLE", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret", config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @Test
    fun `self-managed deployments pass legacy access key fields through unchanged`() {
        val config =
            make(
                """"access_key_id": "", "role_arn": "arn:aws:iam::123456789012:role/example",""",
                selfManaged,
            )

        assertEquals("", config.awsAccessKeyConfiguration.accessKeyId)
    }

    @Test
    fun `explicit access key authentication wins over legacy role and keys`() {
        val config =
            make(
                """
                "access_key_id": "LEGACYKEY",
                "secret_access_key": "legacy-secret",
                "role_arn": "arn:aws:iam::123456789012:role/legacy",
                "aws_authentication": {
                    "authentication_type": "access_key",
                    "access_key_id": "NEWKEY",
                    "secret_access_key": "new-secret"
                },
                """,
                cloud,
                S3V2SpecificationCloud::class.java,
            )

        assertEquals("NEWKEY", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("new-secret", config.awsAccessKeyConfiguration.secretAccessKey)
        assertNull(config.awsArnRoleConfiguration.roleArn)
    }

    @Test
    fun `explicit iam role authentication wins over legacy keys`() {
        val config =
            make(
                """
                "access_key_id": "LEGACYKEY",
                "secret_access_key": "legacy-secret",
                "role_arn": "arn:aws:iam::123456789012:role/legacy",
                "aws_authentication": {
                    "authentication_type": "iam_role",
                    "role_arn": "arn:aws:iam::123456789012:role/new"
                },
                """,
                cloud,
                S3V2SpecificationCloud::class.java,
            )

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
        assertEquals(
            "arn:aws:iam::123456789012:role/new",
            config.awsArnRoleConfiguration.roleArn,
        )
    }

    @Test
    fun `explicit default authentication on self-managed clears legacy keys and role`() {
        val config =
            make(
                """
                "access_key_id": "LEGACYKEY",
                "secret_access_key": "legacy-secret",
                "role_arn": "arn:aws:iam::123456789012:role/legacy",
                "aws_authentication": {
                    "authentication_type": "default"
                },
                """,
                selfManaged,
            )

        assertNull(config.awsAccessKeyConfiguration.accessKeyId)
        assertNull(config.awsAccessKeyConfiguration.secretAccessKey)
        assertNull(config.awsArnRoleConfiguration.roleArn)
    }

    @Test
    fun `cloud rejects explicit default authentication at runtime`() {
        val error =
            assertThrows<ConfigErrorException> {
                make(
                    """"aws_authentication": {"authentication_type": "default"},""",
                    cloud,
                    S3V2SpecificationOss::class.java,
                )
            }

        assertEquals(CLOUD_CREDENTIALS_REQUIRED_MESSAGE, error.message)
    }

    @Test
    fun `cloud spec rejects explicit default authentication during parsing`() {
        assertThrows<Exception> {
            make(
                """"aws_authentication": {"authentication_type": "default"},""",
                cloud,
                S3V2SpecificationCloud::class.java,
            )
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """"aws_authentication": {"authentication_type": "access_key", "access_key_id": "", "secret_access_key": "secret"},""",
                """"aws_authentication": {"authentication_type": "access_key", "access_key_id": "AKIAEXAMPLE", "secret_access_key": " "},""",
                """"aws_authentication": {"authentication_type": "access_key", "access_key_id": "AKIAEXAMPLE"},""",
            ],
    )
    fun `explicit access key rejects missing or blank keys`(authField: String) {
        assertThrows<ConfigErrorException> {
            make(authField, cloud, S3V2SpecificationCloud::class.java)
        }
        assertThrows<ConfigErrorException> {
            make(authField, selfManaged, S3V2SpecificationOss::class.java)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """"aws_authentication": {"authentication_type": "iam_role", "role_arn": ""},""",
                """"aws_authentication": {"authentication_type": "iam_role", "role_arn": " "},""",
                """"aws_authentication": {"authentication_type": "iam_role"},""",
            ],
    )
    fun `explicit iam role rejects missing or blank role arn`(authField: String) {
        assertThrows<ConfigErrorException> {
            make(authField, cloud, S3V2SpecificationCloud::class.java)
        }
        assertThrows<ConfigErrorException> {
            make(authField, selfManaged, S3V2SpecificationOss::class.java)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "missing",
                "emptyAccessKey",
                "blankAccessKey",
                "emptySecretKey",
                "blankSecretKey",
                "emptyExternalId",
                "blankExternalId",
            ],
    )
    fun `cloud explicit iam role rejects missing or blank bootstrap credentials`(caseName: String) {
        val error =
            assertThrows<ConfigErrorException> {
                make(
                    """"aws_authentication": {"authentication_type": "iam_role", "role_arn": "$ROLE_ARN"},""",
                    cloud,
                    S3V2SpecificationCloud::class.java,
                    assumeRoleCredentials = incompleteBootstrapCredentials(caseName),
                )
            }

        assertEquals(ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "missing",
                "emptyAccessKey",
                "blankAccessKey",
                "emptySecretKey",
                "blankSecretKey",
                "emptyExternalId",
                "blankExternalId",
            ],
    )
    fun `cloud legacy role rejects missing or blank bootstrap credentials`(caseName: String) {
        val error =
            assertThrows<ConfigErrorException> {
                make(
                    """"role_arn": "$ROLE_ARN", "access_key_id": " ",""",
                    cloud,
                    S3V2SpecificationCloud::class.java,
                    assumeRoleCredentials = incompleteBootstrapCredentials(caseName),
                )
            }

        assertEquals(ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """"aws_authentication": {"authentication_type": "access_key", "access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret"},""",
                """"access_key_id": "AKIAEXAMPLE", "secret_access_key": "secret", "role_arn": "$ROLE_ARN",""",
            ],
    )
    fun `cloud access key auth succeeds without bootstrap credentials`(credentialFields: String) {
        val config =
            make(
                credentialFields,
                cloud,
                S3V2SpecificationCloud::class.java,
                assumeRoleCredentials = null,
            )

        assertEquals("AKIAEXAMPLE", config.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret", config.awsAccessKeyConfiguration.secretAccessKey)
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "blankAccessKey", "blankSecretKey", "blankExternalId"])
    fun `self-managed iam role succeeds without bootstrap credentials`(caseName: String) {
        val explicitConfig =
            make(
                """"aws_authentication": {"authentication_type": "iam_role", "role_arn": "$ROLE_ARN"},""",
                selfManaged,
                S3V2SpecificationOss::class.java,
                assumeRoleCredentials = incompleteBootstrapCredentials(caseName),
            )
        assertNull(explicitConfig.awsAccessKeyConfiguration.accessKeyId)
        assertEquals(ROLE_ARN, explicitConfig.awsArnRoleConfiguration.roleArn)

        val legacyConfig =
            make(
                """"role_arn": "$ROLE_ARN",""",
                selfManaged,
                S3V2SpecificationOss::class.java,
                assumeRoleCredentials = incompleteBootstrapCredentials(caseName),
            )
        assertNull(legacyConfig.awsAccessKeyConfiguration.accessKeyId)
        assertEquals(ROLE_ARN, legacyConfig.awsArnRoleConfiguration.roleArn)
    }

    private fun incompleteBootstrapCredentials(caseName: String): AwsAssumeRoleCredentials? =
        when (caseName) {
            "missing" -> null
            "emptyAccessKey" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(accessKey = "")
            "blankAccessKey" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(accessKey = " ")
            "emptySecretKey" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(secretKey = "")
            "blankSecretKey" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(secretKey = " ")
            "emptyExternalId" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(externalId = "")
            "blankExternalId" -> VALID_ASSUME_ROLE_CREDENTIALS.copy(externalId = " ")
            else -> throw IllegalArgumentException("Unknown case: $caseName")
        }

    companion object {
        private const val ROLE_ARN = "arn:aws:iam::123456789012:role/example"
        private val VALID_ASSUME_ROLE_CREDENTIALS =
            AwsAssumeRoleCredentials(
                accessKey = "bootstrap-key",
                secretKey = "bootstrap-secret",
                externalId = "external-id",
            )
    }
}
