/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
}
