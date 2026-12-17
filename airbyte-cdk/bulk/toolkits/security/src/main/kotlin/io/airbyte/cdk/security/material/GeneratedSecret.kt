/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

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

        // The recordings that are open now. Empty unless a test opened one.
        private val recordings = CopyOnWriteArrayList<Recording>()

        /** 32 random bytes from one shared `SecureRandom`, base64url without padding. */
        fun generate(): GeneratedSecret {
            val bytes = ByteArray(SIZE_IN_BYTES).also(random::nextBytes)
            val secret =
                GeneratedSecret(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
            for (recording in recordings) recording.add(secret)
            return secret
        }

        /**
         * For the tests of the toolkit and its test fixtures: starts to collect every secret that
         * any thread generates, until the recording is closed. A test reads the values to assert
         * that none of them shows in an output.
         *
         * A secret that was generated before the recording started is not in it, also when a file
         * that it protects is used again later. Start the recording before the first operation.
         */
        internal fun record(): Recording = Recording().also { recordings.add(it) }
    }

    /** The value. The characters are letters, digits, `-` and `_`. */
    fun reveal(): String = value

    override fun toString(): String = "GeneratedSecret(***)"

    /** The secrets generated while it is open. See [record]. */
    internal class Recording internal constructor() : AutoCloseable {
        private val secrets = CopyOnWriteArrayList<GeneratedSecret>()

        internal fun add(secret: GeneratedSecret) {
            secrets.add(secret)
        }

        /** The values of the secrets generated so far, oldest first. Readable after [close]. */
        fun values(): List<String> = secrets.map { it.reveal() }

        /** Stops collecting. Safe to call twice. */
        override fun close() {
            recordings.remove(this)
        }

        override fun toString(): String = "Recording(${secrets.size} secrets)"
    }
}
