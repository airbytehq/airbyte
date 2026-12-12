/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.util.Base64

private val log = KotlinLogging.logger {}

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
        val certificates = readCertificates(pem)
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

    /**
     * Reads the certificates one at a time and stops at the first content that is not a
     * certificate. source-mssql reads only the first certificate and ignores what follows it, so
     * every value it accepts is accepted here too, and the certificates that follow are trusted as
     * well.
     */
    private fun readCertificates(pem: String): List<Certificate> {
        // Trimmed, so that an indented first line is read too.
        val bytes = pem.trim().toByteArray(Charsets.UTF_8)
        val input = ByteArrayInputStream(bytes)
        val factory = CertificateFactory.getInstance("X.509")
        val certificates = mutableListOf<Certificate>()
        while (input.available() > 0) {
            val offset = bytes.size - input.available()
            try {
                certificates += factory.generateCertificate(input)
            } catch (_: CertificateException) {
                val rest = String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
                if (certificates.isNotEmpty() && rest.contains(PEM_BLOCK_START)) {
                    log.warn {
                        "Certificate: read ${certificates.size} certificate(s) and ignored the " +
                            "content after them, which is not a certificate."
                    }
                }
                break
            }
        }
        return certificates
    }

    private const val PEM_BLOCK_START = "-----BEGIN"
}
