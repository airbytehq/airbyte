/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.load.command.dlq

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ValidatedJsonUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ObjectStorageConfigTest {
    @ParameterizedTest
    @ValueSource(strings = ["", ",\"access_key_id\":\"key\"", ",\"secret_access_key\":\"secret\""])
    fun `Cloud S3 object storage rejects missing credentials before building a config`(
        credentials: String,
    ) {
        val exception =
            assertThrows(ConfigErrorException::class.java) {
                s3Spec(credentials).toObjectStorageConfig(isCloud = true)
            }

        assertTrue(exception.message!!.contains("object_storage_config"))
    }

    @Test
    fun `Cloud S3 object storage accepts a key pair or a role`() {
        val keyConfig =
            s3Spec(",\"access_key_id\":\"key\",\"secret_access_key\":\"secret\"")
                .toObjectStorageConfig(isCloud = true) as S3ObjectStorageConfig<*>
        assertEquals("key", keyConfig.awsAccessKeyConfiguration.accessKeyId)
        assertEquals("secret", keyConfig.awsAccessKeyConfiguration.secretAccessKey)

        val roleArn = "arn:aws:iam::123456789012:role/example"
        val roleConfig =
            s3Spec(",\"role_arn\":\"$roleArn\",\"access_key_id\":\"incomplete\"")
                .toObjectStorageConfig(isCloud = true) as S3ObjectStorageConfig<*>
        assertEquals(roleArn, roleConfig.awsArnRoleConfiguration.roleArn)
        assertEquals(null, roleConfig.awsAccessKeyConfiguration.accessKeyId)
    }

    @Test
    fun `self-managed S3 object storage can omit credentials`() {
        assertTrue(s3Spec("").toObjectStorageConfig(isCloud = false) is S3ObjectStorageConfig<*>)
    }

    private fun s3Spec(credentials: String): ObjectStorageSpec =
        ValidatedJsonUtils.parseUnvalidated(
            """{"storage_type":"S3","s3_bucket_name":"bucket"$credentials}""",
            ObjectStorageSpec::class.java,
        )

    @Test
    fun `normalizePathFormat should not duplicate trailing slash`() {
        assertEquals("my/path/", normalizePathFormat("my/path/"))
    }

    @Test
    fun `normalizePathFormat should uppercase and $ to variables`() {
        assertEquals("my/${'$'}{STREAM_NAME}/", normalizePathFormat("my/{stream_name}/"))
    }

    @Test
    fun `normalizePathFormat should process all variables`() {
        assertEquals(
            "${'$'}{NAMESPACE}/and/${'$'}{STREAM_NAME}/${'$'}{DAY}/",
            normalizePathFormat("{namespace}/and/{stream_name}/{day}/"),
        )
    }
}
