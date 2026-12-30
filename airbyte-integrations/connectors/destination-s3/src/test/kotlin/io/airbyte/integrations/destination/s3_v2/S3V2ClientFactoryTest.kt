/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.s3_v2

import aws.sdk.kotlin.runtime.auth.credentials.DefaultChainCredentialsProvider
import aws.sdk.kotlin.runtime.auth.credentials.StaticCredentialsProvider
import aws.sdk.kotlin.runtime.auth.credentials.StsAssumeRoleCredentialsProvider
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.command.aws.AWSAccessKeyConfiguration
import io.airbyte.cdk.load.command.aws.AWSArnRoleConfiguration
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class S3V2ClientFactoryTest {
    private val cloud = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    private val selfManaged = emptySet<FeatureFlag>()
    private val noKeys = AWSAccessKeyConfiguration(accessKeyId = null, secretAccessKey = null)
    private val roleOnly = AWSArnRoleConfiguration(roleArn = ROLE_ARN)

    @ParameterizedTest
    @ValueSource(strings = ["missing", "emptyKeys", "blankAccessKey", "blankSecretKey"])
    fun `self-managed role without bootstrap keys uses default credential chain`(caseName: String) {
        val assumeRoleCredentials =
            when (caseName) {
                "missing" -> null
                "emptyKeys" ->
                    AwsAssumeRoleCredentials(accessKey = "", secretKey = "", externalId = "")
                "blankAccessKey" ->
                    AwsAssumeRoleCredentials(accessKey = " ", secretKey = "secret", externalId = "")
                "blankSecretKey" ->
                    AwsAssumeRoleCredentials(accessKey = "key", secretKey = " ", externalId = "")
                else -> throw IllegalArgumentException("Unknown case: $caseName")
            }

        val provider =
            S3V2ClientFactory.resolveCredentialsProvider(
                keyConfig = noKeys,
                arnRoleConfig = roleOnly,
                assumeRoleCredentials = assumeRoleCredentials,
                featureFlags = selfManaged,
            )

        val stsProvider = assertInstanceOf(StsAssumeRoleCredentialsProvider::class.java, provider)
        assertInstanceOf(
            DefaultChainCredentialsProvider::class.java,
            stsProvider.bootstrapCredentialsProvider,
        )
        assertEquals(ROLE_ARN, stsProvider.assumeRoleParameters.roleArn)
        assertNull(stsProvider.assumeRoleParameters.externalId)
    }

    @Test
    fun `self-managed role without bootstrap keys forwards external id when injected`() {
        val provider =
            S3V2ClientFactory.resolveCredentialsProvider(
                keyConfig = noKeys,
                arnRoleConfig = roleOnly,
                assumeRoleCredentials =
                    AwsAssumeRoleCredentials(
                        accessKey = "",
                        secretKey = "",
                        externalId = "external-id",
                    ),
                featureFlags = selfManaged,
            )

        val stsProvider = assertInstanceOf(StsAssumeRoleCredentialsProvider::class.java, provider)
        assertInstanceOf(
            DefaultChainCredentialsProvider::class.java,
            stsProvider.bootstrapCredentialsProvider,
        )
        assertEquals(ROLE_ARN, stsProvider.assumeRoleParameters.roleArn)
        assertEquals("external-id", stsProvider.assumeRoleParameters.externalId)
    }

    @ParameterizedTest
    @ValueSource(strings = ["withExternalId", "blankExternalId"])
    fun `self-managed role with bootstrap keys uses static bootstrap credentials`(
        caseName: String,
    ) {
        val externalId = if (caseName == "withExternalId") "external-id" else " "
        val provider =
            S3V2ClientFactory.resolveCredentialsProvider(
                keyConfig = noKeys,
                arnRoleConfig = roleOnly,
                assumeRoleCredentials =
                    AwsAssumeRoleCredentials(
                        accessKey = "bootstrap-key",
                        secretKey = "bootstrap-secret",
                        externalId = externalId,
                    ),
                featureFlags = selfManaged,
            )

        val stsProvider = assertInstanceOf(StsAssumeRoleCredentialsProvider::class.java, provider)
        val bootstrap =
            assertInstanceOf(
                StaticCredentialsProvider::class.java,
                stsProvider.bootstrapCredentialsProvider,
            )
        val resolved = runBlocking { bootstrap.resolve() }
        assertEquals("bootstrap-key", resolved.accessKeyId)
        assertEquals("bootstrap-secret", resolved.secretAccessKey)
        assertEquals(ROLE_ARN, stsProvider.assumeRoleParameters.roleArn)
        if (caseName == "withExternalId") {
            assertEquals("external-id", stsProvider.assumeRoleParameters.externalId)
        } else {
            assertNull(stsProvider.assumeRoleParameters.externalId)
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
    fun `cloud role rejects missing or blank bootstrap credentials`(caseName: String) {
        val bootstrapCredentials =
            when (caseName) {
                "missing" -> null
                "emptyAccessKey" -> VALID_BOOTSTRAP.copy(accessKey = "")
                "blankAccessKey" -> VALID_BOOTSTRAP.copy(accessKey = " ")
                "emptySecretKey" -> VALID_BOOTSTRAP.copy(secretKey = "")
                "blankSecretKey" -> VALID_BOOTSTRAP.copy(secretKey = " ")
                "emptyExternalId" -> VALID_BOOTSTRAP.copy(externalId = "")
                "blankExternalId" -> VALID_BOOTSTRAP.copy(externalId = " ")
                else -> throw IllegalArgumentException("Unknown case: $caseName")
            }

        val error =
            assertThrows<ConfigErrorException> {
                S3V2ClientFactory.resolveCredentialsProvider(
                    keyConfig = noKeys,
                    arnRoleConfig = roleOnly,
                    assumeRoleCredentials = bootstrapCredentials,
                    featureFlags = cloud,
                )
            }

        assertEquals(ROLE_BOOTSTRAP_CREDENTIALS_MISSING_MESSAGE, error.message)
    }

    @Test
    fun `cloud role with complete bootstrap credentials uses static bootstrap credentials`() {
        val provider =
            S3V2ClientFactory.resolveCredentialsProvider(
                keyConfig = noKeys,
                arnRoleConfig = roleOnly,
                assumeRoleCredentials = VALID_BOOTSTRAP,
                featureFlags = cloud,
            )

        val stsProvider = assertInstanceOf(StsAssumeRoleCredentialsProvider::class.java, provider)
        val bootstrap =
            assertInstanceOf(
                StaticCredentialsProvider::class.java,
                stsProvider.bootstrapCredentialsProvider,
            )
        val resolved = runBlocking { bootstrap.resolve() }
        assertEquals("bootstrap-key", resolved.accessKeyId)
        assertEquals("bootstrap-secret", resolved.secretAccessKey)
        assertEquals(ROLE_ARN, stsProvider.assumeRoleParameters.roleArn)
        assertEquals("external-id", stsProvider.assumeRoleParameters.externalId)
    }

    @Test
    fun `cloud rejects default credential chain when neither keys nor role are configured`() {
        val error =
            assertThrows<ConfigErrorException> {
                S3V2ClientFactory.resolveCredentialsProvider(
                    keyConfig = noKeys,
                    arnRoleConfig = AWSArnRoleConfiguration(roleArn = null),
                    assumeRoleCredentials = null,
                    featureFlags = cloud,
                )
            }

        assertEquals(CLOUD_CREDENTIALS_REQUIRED_MESSAGE, error.message)
    }

    @Test
    fun `self-managed without keys or role uses default credential chain`() {
        val provider =
            S3V2ClientFactory.resolveCredentialsProvider(
                keyConfig = noKeys,
                arnRoleConfig = AWSArnRoleConfiguration(roleArn = null),
                assumeRoleCredentials = null,
                featureFlags = selfManaged,
            )

        assertInstanceOf(DefaultChainCredentialsProvider::class.java, provider)
    }

    companion object {
        private const val ROLE_ARN = "arn:aws:iam::123456789012:role/example"
        private val VALID_BOOTSTRAP =
            AwsAssumeRoleCredentials(
                accessKey = "bootstrap-key",
                secretKey = "bootstrap-secret",
                externalId = "external-id",
            )
    }
}
