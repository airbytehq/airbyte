/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import java.security.PublicKey
import java.util.Base64
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.digest.BuiltinDigests
import org.apache.sshd.common.util.buffer.ByteArrayBuffer

/**
 * The public keys a user trusts for one SSH bastion, parsed from the pasted content of the Trusted
 * Host Keys and Trusted Host CA Keys settings.
 *
 * Every input is pasted content. Nothing here reads a `known_hosts` file, a directory or a key
 * store.
 */
internal class SshTrustedHostMaterial(
    /** Plain host keys: the bastion must present one of them. */
    val hostKeys: List<PublicKey>,
    /**
     * Host certificate authority keys: the bastion's host certificate must chain to one of them.
     */
    val caKeys: List<PublicKey>,
) {
    /** True when neither setting holds a key: the bastion's identity is then not verified. */
    val isEmpty: Boolean
        get() = hostKeys.isEmpty() && caKeys.isEmpty()

    /** `ssh-ed25519 SHA256:...` for every trusted host key. */
    val hostKeyDescriptions: List<String>
        get() = hostKeys.map { describeSshPublicKey(it) }

    /** `ssh-ed25519 SHA256:...` for every trusted host CA key. */
    val caKeyDescriptions: List<String>
        get() = caKeys.map { describeSshPublicKey(it) }

    companion object {
        val NONE = SshTrustedHostMaterial(emptyList(), emptyList())

        /**
         * Parses both settings.
         *
         * @throws ConfigErrorException when a line is not understood; see [SshTrustedKeyParser].
         */
        fun parse(
            trustedHostKeys: String?,
            trustedHostCaKeys: String?,
        ): SshTrustedHostMaterial =
            SshTrustedHostMaterial(
                hostKeys =
                    SshTrustedKeyParser.parse(
                        trustedHostKeys,
                        SshTrustedKeyParser.Setting.HOST_KEYS,
                    ),
                caKeys =
                    SshTrustedKeyParser.parse(
                        trustedHostCaKeys,
                        SshTrustedKeyParser.Setting.HOST_CA_KEYS,
                    ),
            )
    }
}

/**
 * Parses pasted public key lines. Blank lines and lines starting with `#` are skipped; every other
 * line must be one of:
 * - a bare public key: `ssh-ed25519 AAAA... [comment]`
 * - in the Trusted Host Keys setting, a `known_hosts` line: `host[,host] keytype base64 [comment]`,
 *   including `[host]:port` and hashed `|1|salt|hash` host fields, so the output of `ssh-keyscan`
 *   can be pasted as it is
 * - in the Trusted Host CA Keys setting, a `known_hosts` line that says it is one: `@cert-authority
 *   [host[,host]] keytype base64 [comment]`. A line with a host field and without the marker is a
 *   host key line and is refused there.
 *
 * The host field is ignored: a setting belongs to exactly one bastion, so every key in it is
 * trusted for that bastion and for nothing else. The one exception is a host field with a negated
 * pattern (`!host`), which in a `known_hosts` file says that the line is NOT for that host: such a
 * line is refused, because trusting its key would turn its meaning around.
 *
 * The parser fails closed. A line that is not understood is a [ConfigErrorException] that names the
 * setting and the line number, never a skipped line. The library readers
 * (`KnownHostEntry.readKnownHostEntries`, `AuthorizedKeyEntry.readAuthorizedKeys`) log and drop the
 * lines they do not understand, bare keys included, which would silently turn a bad paste into
 * "nothing is configured", that is, into "every host key is accepted".
 *
 * Messages never echo the offending line: it is user input, and it may be a private key pasted into
 * the wrong setting. For the same reason no library exception is attached as a cause.
 */
internal object SshTrustedKeyParser {
    enum class Setting(val displayName: String) {
        HOST_KEYS(TRUSTED_HOST_KEYS_SETTING),
        HOST_CA_KEYS(TRUSTED_HOST_CA_KEYS_SETTING),
    }

    /** The plain key types a bastion host key or a host CA key may have. */
    val SUPPORTED_KEY_TYPES: List<String> =
        listOf(
            "ssh-ed25519",
            "ecdsa-sha2-nistp256",
            "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521",
            "ssh-rsa",
        )

    /** Key types that are recognized so that the message can say why the line is refused. */
    private val UNSUPPORTED_KEY_TYPES: Set<String> =
        setOf(
            "ssh-dss",
            "sk-ssh-ed25519@openssh.com",
            "sk-ecdsa-sha2-nistp256@openssh.com",
        )

    private const val CERTIFICATE_TYPE_SUFFIX = "-cert-v01@openssh.com"
    private const val MARKER_CERT_AUTHORITY = "@cert-authority"
    private const val MARKER_REVOKED = "@revoked"
    private val WHITESPACE = Regex("\\s+")

    /**
     * Returns the keys in [content], in order. Null or blank content is "not configured" and
     * returns an empty list. Content that has text but no key line (comments only, as `ssh-keyscan`
     * prints when it cannot reach the host) is refused: treating it as "not configured" would
     * accept every host key where the user meant to pin one.
     */
    fun parse(content: String?, setting: Setting): List<PublicKey> {
        if (content.isNullOrBlank()) return emptyList()
        val keys = mutableListOf<PublicKey>()
        content.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            keys.add(parseLine(line, index + 1, setting))
        }
        if (keys.isEmpty()) {
            throw SshTunnelConfigErrorException(
                "${setting.displayName}: no public key was found, only comment lines. Paste at " +
                    "least one public key line, or leave the setting empty.",
            )
        }
        return keys
    }

    private fun parseLine(line: String, lineNumber: Int, setting: Setting): PublicKey {
        fun refuse(reason: String): Nothing =
            throw SshTunnelConfigErrorException("${setting.displayName}, line $lineNumber: $reason")

        var tokens: List<String> = line.split(WHITESPACE)
        val hasMarker: Boolean = tokens.first().startsWith("@")
        if (hasMarker) {
            when (tokens.first()) {
                MARKER_REVOKED ->
                    refuse(
                        "$MARKER_REVOKED entries are not supported. Remove the line; a key is " +
                            "trusted only when it is listed.",
                    )
                MARKER_CERT_AUTHORITY ->
                    if (setting == Setting.HOST_KEYS) {
                        refuse(
                            "this is a $MARKER_CERT_AUTHORITY entry. Paste certificate authority " +
                                "keys into the $TRUSTED_HOST_CA_KEYS_SETTING setting instead.",
                        )
                    }
                else -> refuse("the line starts with a marker that is not supported.")
            }
            tokens = tokens.drop(1)
        }
        // The key type is the first token (bare key) or the second one (after a host field).
        val candidates: List<String> = tokens.take(2)
        if (candidates.any { it.endsWith(CERTIFICATE_TYPE_SUFFIX) }) {
            refuse(
                when (setting) {
                    Setting.HOST_KEYS ->
                        "this is a host certificate, not a host key. Paste the plain host public " +
                            "key, or trust the authority that signed the certificate with the " +
                            "$TRUSTED_HOST_CA_KEYS_SETTING setting."
                    Setting.HOST_CA_KEYS ->
                        "this is a certificate. A certificate authority is given by its plain " +
                            "public key."
                },
            )
        }
        val typeIndex: Int = candidates.indexOfFirst { it in SUPPORTED_KEY_TYPES }
        if (typeIndex < 0) {
            val unsupported: String? = candidates.firstOrNull { it in UNSUPPORTED_KEY_TYPES }
            if (unsupported != null) {
                refuse(
                    "keys of type $unsupported are not supported. Supported key types: " +
                        "${SUPPORTED_KEY_TYPES.joinToString()}.",
                )
            }
            refuse(
                "this is not a public key line. Expected '[host] <key type> <base64 key> " +
                    "[comment]' with a key type of ${SUPPORTED_KEY_TYPES.joinToString()}" +
                    if (line.startsWith("-----")) {
                        ". The line looks like part of a PEM block; this setting takes public " +
                            "keys in the one-line OpenSSH format."
                    } else {
                        "."
                    },
            )
        }
        if (typeIndex == 1 && tokens.first().split(',').any { it.startsWith("!") }) {
            refuse(
                "the host field has a negated pattern ('!'). A line of this setting says which " +
                    "key is trusted for this jump server, whatever host name it carries, and a " +
                    "negated host cannot mean that. Remove the line, or the negated pattern.",
            )
        }
        if (typeIndex == 1 && setting == Setting.HOST_CA_KEYS && !hasMarker) {
            refuse(
                "this is a host key line, with a host field and without the " +
                    "$MARKER_CERT_AUTHORITY marker. Paste the public key of the certificate " +
                    "authority alone, or paste host keys into the $TRUSTED_HOST_KEYS_SETTING " +
                    "setting.",
            )
        }
        val keyType: String = tokens[typeIndex]
        val encoded: String =
            tokens.getOrNull(typeIndex + 1)
                ?: refuse("the $keyType key type is not followed by the base64 key.")
        val key: PublicKey? =
            try {
                val buffer = ByteArrayBuffer(Base64.getDecoder().decode(encoded))
                buffer.rawPublicKey.takeIf { buffer.available() == 0 }
            } catch (_: Exception) {
                null
            }
        // The blob names its own key type; it has to be the declared one, and a plain key.
        if (key == null || key is OpenSshCertificate || KeyUtils.getKeyType(key) != keyType) {
            refuse(
                "the $keyType key cannot be decoded. Check that the whole line was copied.",
            )
        }
        return key
    }
}

/** Display names of the settings, used in every message that tells the user what to change. */
internal const val TRUSTED_HOST_KEYS_SETTING = "Trusted Host Keys"
internal const val TRUSTED_HOST_CA_KEYS_SETTING = "Trusted Host CA Keys"
internal const val SSH_KEY_PASSPHRASE_SETTING = "SSH Private Key Passphrase"
internal const val SSH_PRIVATE_KEY_SETTING = "SSH Private Key"

/**
 * `<key type> SHA256:<fingerprint>` of a plain public key, as `ssh-keygen -l` and `ssh-keyscan`
 * users know it. Public key fingerprints are not secrets.
 *
 * Do not pass an [OpenSshCertificate]: `KeyUtils.getFingerPrint` hashes the whole certificate blob,
 * which is neither the fingerprint of the certified host key nor that of the CA key. Unwrap
 * [OpenSshCertificate.getCertPubKey] or [OpenSshCertificate.getCaPubKey] first.
 */
internal fun describeSshPublicKey(key: PublicKey): String =
    "${KeyUtils.getKeyType(key)} ${KeyUtils.getFingerPrint(BuiltinDigests.sha256, key)}"
