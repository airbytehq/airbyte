/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import java.nio.file.Path
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class GeneratedSecretTest {

    @Test
    fun `the value is 32 random bytes as base64url without padding`() {
        val value = GeneratedSecret.generate().reveal()
        assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(value), "unexpected shape")
        assertEquals(32, Base64.getUrlDecoder().decode(value).size)
    }

    @Test
    fun `every secret has its own value`() {
        val values = MaterialTestSupport.together(8) { List(50) { GeneratedSecret.generate() } }
        val all = values.flatten().map { it.reveal() }
        assertEquals(400, all.toSet().size)
    }

    @Test
    fun `reveal returns the same value each time`() {
        val secret = GeneratedSecret.generate()
        assertEquals(secret.reveal(), secret.reveal())
    }

    @Test
    fun `printing a secret does not show the value`() {
        val secret = GeneratedSecret.generate()
        assertEquals("GeneratedSecret(***)", secret.toString())
        assertEquals("password=GeneratedSecret(***)", "password=$secret")
        assertFalse(listOf(secret).toString().contains(secret.reveal()))
        assertFalse(mapOf("trustStorePassword" to secret).toString().contains(secret.reveal()))
    }

    @Test
    fun `two secrets are equal only when they are the same object`() {
        val secret = GeneratedSecret.generate()
        assertEquals(secret, secret)
        assertNotEquals(secret, GeneratedSecret.generate())
        assertEquals(System.identityHashCode(secret), secret.hashCode())
    }

    @Test
    fun `a recording holds the secrets generated while it is open`() {
        val before = GeneratedSecret.generate()
        val recording = GeneratedSecret.record()
        val during = recording.use {
            // Other tests generate secrets at the same time, so the recording can hold more.
            MaterialTestSupport.together(4) { List(10) { GeneratedSecret.generate() } }
                .flatten()
                .map { secret -> secret.reveal() }
        }
        val after = GeneratedSecret.generate()

        assertTrue(recording.values().containsAll(during))
        assertFalse(before.reveal() in recording.values())
        assertFalse(after.reveal() in recording.values())
        recording.close()
        assertTrue(recording.values().containsAll(during))
    }

    @Test
    fun `a recording holds the password of a key store file written while it is open`(
        @TempDir parent: Path,
    ) {
        val files = MaterialTestSupport.files(parent)
        try {
            val trust =
                TrustMaterial.fromPem(TestCertificateAuthority().certificatePem, "CA certificate")
            val (recorded, store) =
                GeneratedSecret.record().use { recording ->
                    val store = trust.toKeyStoreFile(files)
                    recording.values() to store
                }
            assertTrue(store.password.reveal() in recorded)
            // The same file again, after the recording: its password is the recorded one.
            assertEquals(store.password.reveal(), trust.toKeyStoreFile(files).password.reveal())
        } finally {
            MaterialTestSupport.dispose(files)
        }
    }

    @Test
    fun `recordings that overlap each hold what was generated while they were open`() {
        val outer = GeneratedSecret.record()
        val first = GeneratedSecret.generate().reveal()
        val inner = GeneratedSecret.record()
        val second = GeneratedSecret.generate().reveal()
        outer.close()
        val third = GeneratedSecret.generate().reveal()
        inner.close()
        inner.close()
        val fourth = GeneratedSecret.generate().reveal()

        assertTrue(outer.values().containsAll(listOf(first, second)))
        assertFalse(third in outer.values())
        assertTrue(inner.values().containsAll(listOf(second, third)))
        assertFalse(first in inner.values())
        assertFalse(fourth in outer.values() + inner.values())
    }

    @Test
    fun `printing a recording does not show a value`() {
        GeneratedSecret.record().use { recording ->
            val secret = GeneratedSecret.generate()
            assertFalse(recording.toString().contains(secret.reveal()))
        }
    }
}
