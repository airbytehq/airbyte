/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.StringReader
import java.security.KeyPair
import org.apache.sshd.common.NamedResource
import org.apache.sshd.common.config.keys.FilePasswordProvider
import org.apache.sshd.common.session.SessionContext
import org.apache.sshd.common.util.security.SecurityUtils

private val log = KotlinLogging.logger {}

/**
 * Reads the private key of the SSH Private Key setting, which holds the key itself, never a path.
 *
 * Supported, each with and without a passphrase:
 * - the OpenSSH format (`-----BEGIN OPENSSH PRIVATE KEY-----`),
 * - the legacy PEM formats (`-----BEGIN RSA PRIVATE KEY-----`, `-----BEGIN EC PRIVATE KEY-----`),
 * - PKCS#8 (`-----BEGIN PRIVATE KEY-----`, `-----BEGIN ENCRYPTED PRIVATE KEY-----`). The library
 *   decrypts PKCS#8 with BouncyCastle's `bcpkix`, which is why that jar is a dependency.
 *
 * The key may be given on one line with its line breaks written as the two characters `\n`, the
 * form in which connector configurations have always stored it.
 *
 * Every failure is a [ConfigErrorException] that says what to change. The library reports the same
 * mistakes as `FailedLoginException`, `CredentialException`, `StreamCorruptedException` or a plain
 * `IOException`, depending on the key format, and some of its messages quote lines of the input.
 * Neither those messages nor the exceptions are passed on, so that nothing derived from the key or
 * the passphrase can reach a log. The exception's class name alone is logged at debug level; it
 * means nothing to a user and is not in the message.
 */
internal object SshPrivateKeyLoader {
    /**
     * @param keyContent the content of the SSH Private Key setting
     * @param passphrase the content of the SSH Private Key Passphrase setting; null or empty when
     *   the key is not encrypted. A passphrase for a key that is not encrypted is ignored.
     */
    fun load(keyContent: String, passphrase: String?): KeyPair {
        val key: String = keyContent.replace("\\n", "\n")
        val passphraseProvider = RecordingPassphraseProvider(passphrase?.takeIf { it.isNotEmpty() })
        val keyPairs: Collection<KeyPair>? =
            try {
                SecurityUtils.getKeyPairResourceParser()
                    .loadKeyPairs(null, RESOURCE, passphraseProvider, StringReader(key))
            } catch (e: Exception) {
                log.debug { "The SSH private key was not read: ${e.javaClass.name}." }
                throw SshTunnelConfigErrorException(failureMessage(passphraseProvider, e))
            }
        return keyPairs?.firstOrNull()
            ?: throw SshTunnelConfigErrorException(
                "$SSH_PRIVATE_KEY_SETTING: no private key was found. Paste the whole private " +
                    "key file, including its '-----BEGIN ...-----' and '-----END ...-----' lines.",
            )
    }

    private fun failureMessage(passphraseProvider: RecordingPassphraseProvider, e: Exception) =
        when {
            passphraseProvider.wasAsked && passphraseProvider.passphrase == null ->
                "$SSH_PRIVATE_KEY_SETTING: the private key is protected by a passphrase. " +
                    "Set $SSH_KEY_PASSPHRASE_SETTING, or use a key without a passphrase."
            // What the library says about an EC key whose curve is written out as explicit
            // parameters instead of being named, as LibreSSL-based ssh-keygen writes them with
            // `-m PEM` and `-m PKCS8`.
            e.message.orEmpty().contains("not an OID") ->
                "$SSH_PRIVATE_KEY_SETTING: this encoding of the private key is not supported " +
                    "(an EC key with explicit curve parameters). Convert the key to the OpenSSH " +
                    "format with 'ssh-keygen -p -f <key file>' and paste the result."
            passphraseProvider.wasAsked ->
                "$SSH_PRIVATE_KEY_SETTING: the private key cannot be decrypted with the given " +
                    "$SSH_KEY_PASSPHRASE_SETTING. Check the passphrase."
            else ->
                "$SSH_PRIVATE_KEY_SETTING: the private key cannot be read. " +
                    "Paste the whole private key file, unmodified. " +
                    "Supported are RSA, ECDSA and Ed25519 keys in the OpenSSH, PEM and PKCS#8 " +
                    "formats; a key in another encoding can be converted with " +
                    "'ssh-keygen -p -f <key file>'."
        }

    /** The library asks for the passphrase only when the key is encrypted; this remembers it. */
    private class RecordingPassphraseProvider(val passphrase: String?) : FilePasswordProvider {
        @Volatile
        var wasAsked: Boolean = false
            private set

        override fun getPassword(
            session: SessionContext?,
            resourceKey: NamedResource?,
            retryIndex: Int,
        ): String? {
            wasAsked = true
            return passphrase
        }
    }

    /** Stands in for the file name in the library's own log lines. */
    private val RESOURCE: NamedResource = NamedResource.ofName("SSH private key")
}
