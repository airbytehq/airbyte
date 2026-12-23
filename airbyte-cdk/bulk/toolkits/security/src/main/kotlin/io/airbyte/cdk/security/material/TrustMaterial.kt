/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.security.pem.PemCertificates
import io.airbyte.cdk.security.pem.TrailingContent
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.X509Certificate

/**
 * Certificates to trust when verifying a server.
 *
 * Built from the PEM content of a setting. Every certificate of the content is trusted. The
 * functions give the certificates in the forms that drivers take: a key store in memory, or an
 * owner-only file for a driver that only takes a path. The files belong to the
 * [PrivateMaterialFiles] that is passed, and the same certificates give the same file again.
 *
 * The toolkit returns values and leaves the properties of the driver to the connector.
 */
class TrustMaterial
private constructor(
    /** The certificates, in the order of the pasted content, each one once. */
    val certificates: List<X509Certificate>,
    private val setting: String,
) {
    companion object {
        private const val PEM_KIND = "trusted-certificates"
        private const val STORE_KIND = "trust-store"

        /**
         * The certificates of [pem]. See [PemCertificates.parse] for what is read and skipped.
         *
         * @param setting the title of the setting, as the user sees it; used in messages.
         * @throws ConfigErrorException when [pem] is blank or has no certificate, or per
         *   [trailing].
         */
        fun fromPem(
            pem: String,
            setting: String,
            trailing: TrailingContent = TrailingContent.REFUSE,
        ): TrustMaterial = TrustMaterial(PemCertificates.parse(pem, setting, trailing), setting)

        /** Null when [pem] is null or blank: the setting is not configured. */
        fun fromPemOrNull(
            pem: String?,
            setting: String,
            trailing: TrailingContent = TrailingContent.REFUSE,
        ): TrustMaterial? = if (pem.isNullOrBlank()) null else fromPem(pem, setting, trailing)
    }

    /**
     * In-memory PKCS12 key store, one entry per certificate: `certificate-0` .. `certificate-n`.
     */
    fun toKeyStore(): KeyStore =
        MaterialSupport.newKeyStore().also { keyStore ->
            certificates.forEachIndexed { index, certificate ->
                keyStore.setCertificateEntry("certificate-$index", certificate)
            }
        }

    /**
     * PEM file with every certificate, re-encoded. For a driver that takes a PEM path.
     *
     * @throws SystemErrorException when the file cannot be written.
     */
    fun toPemFile(
        files: PrivateMaterialFiles = PrivateMaterialFiles.process,
        suffix: String = ".crt",
    ): Path =
        files.reuse(digest(PEM_KIND, suffix), { it }) {
            files.write(PEM_KIND, suffix, MaterialSupport.toPem(certificates), setting)
        }

    /**
     * PKCS12 trust store file with a generated password. For a driver that takes a store path.
     *
     * @throws SystemErrorException when the file cannot be written.
     */
    fun toKeyStoreFile(
        files: PrivateMaterialFiles = PrivateMaterialFiles.process,
        suffix: String = ".p12",
    ): KeyStoreFile =
        files.reuse(digest(STORE_KIND, suffix), KeyStoreFile::path) {
            val password = GeneratedSecret.generate()
            val bytes = MaterialSupport.serialize(toKeyStore(), password.reveal().toCharArray())
            val path = files.write(STORE_KIND, suffix, bytes, setting)
            KeyStoreFile(path, MaterialSupport.PKCS12, password)
        }

    override fun toString(): String = "TrustMaterial(certificates=${certificates.size})"

    private fun digest(kind: String, suffix: String): String =
        MaterialSupport.digest(kind, "", suffix, certificates.map { it.encoded })
}
