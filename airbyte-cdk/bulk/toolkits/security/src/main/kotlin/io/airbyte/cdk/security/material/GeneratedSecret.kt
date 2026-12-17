/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.security.SecureRandom
import java.util.Base64

/**
 * A secret the toolkit generated. Printing it never shows the value.
 *
 * The toolkit uses it as the password of each key store it writes. [reveal] is the only way to the
 * value; call it where the value is handed to the driver and do not keep the result. Two secrets
 * are equal only when they are the same object.
 */
class GeneratedSecret private constructor(private val value: String) {
    companion object {
        private const val SIZE_IN_BYTES = 32

        // One generator for the process, kept in a field and created on first use.
        private val random: SecureRandom by lazy { SecureRandom() }

        /** 32 random bytes from one shared `SecureRandom`, base64url without padding. */
        fun generate(): GeneratedSecret {
            val bytes = ByteArray(SIZE_IN_BYTES).also(random::nextBytes)
            return GeneratedSecret(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        }
    }

    /** The value. The characters are letters, digits, `-` and `_`. */
    fun reveal(): String = value

    override fun toString(): String = "GeneratedSecret(***)"
}
