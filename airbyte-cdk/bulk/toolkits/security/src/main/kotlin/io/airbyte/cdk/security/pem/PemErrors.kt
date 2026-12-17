/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException

/**
 * The configuration errors for pasted certificates and keys.
 *
 * Every message starts with the title of a setting and says what is expected there. No message
 * contains a part of the pasted content, a passphrase or a generated password, and no error has a
 * cause: the exception of a parser can quote a line of its input.
 */
internal object PemErrors {
    private const val KEY_FORMATS = "Use a PEM key in PKCS#8, PKCS#1 or SEC1 format."

    fun noCertificate(setting: String) =
        ConfigErrorException(
            "$setting: no certificate found. " +
                "Paste one or more PEM certificates (-----BEGIN CERTIFICATE-----).",
        )

    fun contentBeforeCertificate(setting: String) =
        ConfigErrorException(
            "$setting: content before the first certificate is not a certificate. Paste only " +
                "PEM certificates, each with its -----BEGIN CERTIFICATE----- and " +
                "-----END CERTIFICATE----- line.",
        )

    /** [number] is the 1-based position of the last certificate that was read. */
    fun contentAfterCertificate(setting: String, number: Int) =
        ConfigErrorException("$setting: content after certificate $number is not a certificate.")

    /** [number] is the 1-based position of the certificate in the pasted content. */
    fun unreadableCertificate(setting: String, number: Int) =
        ConfigErrorException("$setting: certificate $number cannot be read.")

    fun noPrivateKey(setting: String) =
        ConfigErrorException("$setting: no private key found. Paste a PEM private key.")

    fun unsupportedKeyFormat(setting: String) =
        ConfigErrorException("$setting: this private key format is not supported. $KEY_FORMATS")

    fun openSshKeyFormat(setting: String) =
        ConfigErrorException(
            "$setting: the OpenSSH private key format is not supported. $KEY_FORMATS",
        )

    fun unsupportedKeyAlgorithm(setting: String) =
        ConfigErrorException(
            "$setting: this kind of private key is not supported. Use an RSA key, an EC key " +
                "on the curve P-256, P-384 or P-521, an Ed25519 key or a DSA key.",
        )

    fun unreadablePrivateKey(setting: String) =
        ConfigErrorException(
            "$setting: the private key cannot be read. " +
                "Paste the complete key, with its first and last line.",
        )

    fun encryptedKey(setting: String, passphraseSetting: String?) =
        ConfigErrorException(
            if (passphraseSetting == null) {
                "$setting: the private key is encrypted. Paste a private key that is not encrypted."
            } else {
                "$setting: the private key is encrypted. Enter its passphrase in $passphraseSetting."
            },
        )

    fun wrongPassphrase(setting: String, passphraseSetting: String?) =
        ConfigErrorException(
            "${passphraseSetting ?: setting}: the passphrase does not open the private key.",
        )

    fun unsupportedKeyEncryption(setting: String) =
        ConfigErrorException(
            "$setting: the private key is encrypted with a cipher or a key derivation that is " +
                "not supported. Use a key in PKCS#8 format that is encrypted with AES-256, or a " +
                "key that is not encrypted.",
        )

    fun ecParametersDoNotFit(setting: String) =
        ConfigErrorException(
            "$setting: the EC PARAMETERS block does not belong to the private key. Paste the " +
                "key with the parameters block that was created with it.",
        )

    fun keyDoesNotBelong(keySetting: String, certificateSetting: String) =
        ConfigErrorException(
            "$keySetting: the private key does not belong to the certificate in " +
                "$certificateSetting.",
        )

    fun notAChain(certificateSetting: String) =
        ConfigErrorException(
            "$certificateSetting: the certificates are not a chain. Paste the client " +
                "certificate first, then the certificate of its issuer, and so on.",
        )
}
