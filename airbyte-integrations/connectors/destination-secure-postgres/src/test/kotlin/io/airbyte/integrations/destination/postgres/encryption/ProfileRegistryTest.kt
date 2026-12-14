/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProfileRegistryTest {
    private val gcpUri =
        "gcp-kms://projects/p/locations/global/keyRings/r/cryptoKeys/k"
    private val baoUri = "openbao://transit_test/keys/test-key"

    private fun profile(provider: String, uri: String) =
        EncryptionProfile(provider = provider, kmsKeyUri = uri)

    private fun registry(vararg profiles: Pair<String, EncryptionProfile>) =
        ProfileRegistry(version = 1, profiles = mapOf(*profiles))

    @Test
    fun `gcp registry stays valid`() {
        val registry = registry("gcp-v1" to profile(KmsProviders.GCP_KMS, gcpUri))
        registry.validate()
        assertEquals(KmsProviders.GCP_KMS, registry.provider())
    }

    @Test
    fun `openbao registry is valid`() {
        val registry = registry("bao-v1" to profile(KmsProviders.OPENBAO_TRANSIT, baoUri))
        registry.validate()
        assertEquals(KmsProviders.OPENBAO_TRANSIT, registry.provider())
    }

    @Test
    fun `a registry mixing providers is rejected`() {
        val mixed =
            registry(
                "gcp-v1" to profile(KmsProviders.GCP_KMS, gcpUri),
                "bao-v1" to profile(KmsProviders.OPENBAO_TRANSIT, baoUri),
            )
        assertThrows<ConfigErrorException> { mixed.validate() }
    }

    @Test
    fun `each provider accepts only its own uri scheme`() {
        assertThrows<ConfigErrorException> {
            registry("a" to profile(KmsProviders.GCP_KMS, baoUri)).validate()
        }
        assertThrows<ConfigErrorException> {
            registry("a" to profile(KmsProviders.OPENBAO_TRANSIT, gcpUri)).validate()
        }
    }

    @Test
    fun `a profile that omits provider keeps the gcp default and cannot use an openbao uri`() {
        assertEquals(KmsProviders.GCP_KMS, EncryptionProfile(kmsKeyUri = baoUri).provider)
        assertThrows<ConfigErrorException> {
            registry("a" to EncryptionProfile(kmsKeyUri = baoUri)).validate()
        }
    }

    @Test
    fun `unknown provider is rejected`() {
        assertThrows<ConfigErrorException> {
            registry("a" to profile("aws-kms", "aws-kms://arn")).validate()
        }
    }

    @Test
    fun `openbao uri grammar rejects traversal and extra segments`() {
        listOf(
                "openbao://transit/keys/../x",
                "openbao://transit/keys/..",
                "openbao://a/b/keys/k",
                "openbao://transit/keys/k/extra",
                "openbao://transit/keys/",
                "openbao:///keys/k",
                "openbao://transit/keys/k?x=1",
                "openbao://transit/keys/k#frag",
                "openbao://user@transit/keys/k",
                "openbao://transit/keys/a b",
                "OPENBAO://transit/keys/k",
            )
            .forEach { uri ->
                assertThrows<ConfigErrorException>(uri) {
                    registry("a" to profile(KmsProviders.OPENBAO_TRANSIT, uri)).validate()
                }
            }
    }

    @Test
    fun `openbao key helper returns mount and key`() {
        assertEquals("transit_test" to "test-key", KmsProviders.openBaoKey(baoUri))
        assertNull(KmsProviders.openBaoKey("openbao://transit/keys/../x"))
        assertNull(KmsProviders.openBaoKey(gcpUri))
    }

    @Test
    fun `validation message does not echo the key uri`() {
        val error =
            assertThrows<ConfigErrorException> {
                registry("a" to profile(KmsProviders.OPENBAO_TRANSIT, "openbao://CANARY/x")).validate()
            }
        assertEquals(false, error.message!!.contains("CANARY"))
    }
}
