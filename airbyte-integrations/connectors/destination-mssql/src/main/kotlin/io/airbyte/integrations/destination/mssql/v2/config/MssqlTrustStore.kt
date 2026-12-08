/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import io.airbyte.cdk.ConfigErrorException
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.util.Base64

/** Builds the trust store the driver uses to verify the server certificate. */
internal object MssqlTrustStore {
    const val TYPE = "PKCS12"

    private val random = SecureRandom()

    data class TrustStore(val path: String, val password: String)

    /**
     * Writes the PEM certificates to a trust store file. The driver reads the file each time it
     * opens a connection, so the file stays until the connector exits.
     */
    fun fromCertificates(pem: String): TrustStore {
        val certificates =
            try {
                CertificateFactory.getInstance("X.509")
                    .generateCertificates(ByteArrayInputStream(pem.trim().toByteArray()))
            } catch (_: CertificateException) {
                emptyList()
            }
        if (certificates.isEmpty()) {
            throw ConfigErrorException(
                "Certificate must contain one or more PEM-encoded X.509 certificates.",
            )
        }

        val keyStore = KeyStore.getInstance(TYPE)
        keyStore.load(null)
        certificates.forEachIndexed { index, certificate ->
            keyStore.setCertificateEntry("certificate-$index", certificate)
        }
        // The password only protects the file's integrity. It is generated for each file.
        val password =
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteArray(32).also(random::nextBytes))
        val file = Files.createTempFile("mssql-trust-store-", ".p12")
        file.toFile().deleteOnExit()
        Files.newOutputStream(file).use { keyStore.store(it, password.toCharArray()) }
        return TrustStore(file.toString(), password)
    }
}
