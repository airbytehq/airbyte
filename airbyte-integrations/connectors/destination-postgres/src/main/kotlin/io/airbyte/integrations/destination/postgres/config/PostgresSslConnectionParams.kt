/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.config

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.destination.postgres.spec.SslMode
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyCa
import io.airbyte.integrations.destination.postgres.spec.SslModeVerifyFull
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory

/** Builds the JDBC SSL parameters for an SSL mode of the connector configuration. */
object PostgresSslConnectionParams {
    const val INVALID_CA_CERTIFICATE_MESSAGE = "The CA certificate is not a valid PEM certificate."
    const val TRUST_STORE_FAILURE_MESSAGE =
        "Could not build the SSL trust store from the provided certificates."

    internal const val TRUST_STORE_PROPERTY = "javax.net.ssl.trustStore"
    internal const val TRUST_STORE_PASSWORD_PROPERTY = "javax.net.ssl.trustStorePassword"
    internal const val TRUST_STORE_TYPE_PROPERTY = "javax.net.ssl.trustStoreType"

    private const val PARAM_SSL = "ssl"
    private const val PARAM_SSLMODE = "sslmode"
    private const val PARAM_SSLFACTORY = "sslfactory"

    // This factory uses the default SSL context of the JVM, which reads the trust store that the
    // javax.net.ssl.trustStore system properties name.
    private const val DEFAULT_JAVA_SSL_FACTORY = "org.postgresql.ssl.DefaultJavaSSLFactory"

    // A JKS store accepts every character in its password. A PKCS12 store accepts printable ASCII
    // only.
    private const val TRUST_STORE_TYPE = "JKS"
    private const val CA_ALIAS_PREFIX = "ca-certificate-"
    private const val CLIENT_ALIAS_PREFIX = "client-certificate-"
    private const val GENERATED_PASSWORD_LENGTH = 32
    private const val PASSWORD_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    fun build(sslMode: SslMode?): Map<String, String> =
        when (sslMode) {
            null -> emptyMap()
            is SslModeVerifyCa -> {
                installTrustStore(
                    caCertificates = parseCaCertificates(sslMode.caCertificate),
                    clientCertificates = emptyList(),
                    password = sslMode.clientKeyPassword,
                )
                verifiedConnectionParams(sslMode)
            }
            is SslModeVerifyFull -> {
                installTrustStore(
                    caCertificates = parseCaCertificates(sslMode.caCertificate),
                    // Only the first certificate of the field becomes a trust anchor. The issuers
                    // of a client certificate chain must not extend the set of trusted CAs.
                    clientCertificates =
                        parseCertificatesOrEmpty(sslMode.clientCertificate).take(1),
                    password = sslMode.clientKeyPassword,
                )
                verifiedConnectionParams(sslMode)
            }
            else -> mapOf(PARAM_SSL to "true", PARAM_SSLMODE to sslMode.mode)
        }

    private fun verifiedConnectionParams(sslMode: SslMode): Map<String, String> =
        mapOf(
            PARAM_SSL to "true",
            PARAM_SSLMODE to sslMode.mode,
            PARAM_SSLFACTORY to DEFAULT_JAVA_SSL_FACTORY,
        )

    /**
     * Writes the certificates to a trust store and makes it the trust store of the JVM.
     *
     * The store is built in this process and saved in a directory that only the connector user can
     * read. The password protects the store file. When the configuration has no password, a random
     * one is used.
     */
    private fun installTrustStore(
        caCertificates: List<Certificate>,
        clientCertificates: List<Certificate>,
        password: String?,
    ) {
        val storePassword = if (password.isNullOrEmpty()) generatePassword() else password
        try {
            val trustStore = KeyStore.getInstance(TRUST_STORE_TYPE)
            trustStore.load(null, null)
            caCertificates.forEachIndexed { index, certificate ->
                trustStore.setCertificateEntry(CA_ALIAS_PREFIX + index, certificate)
            }
            clientCertificates.forEachIndexed { index, certificate ->
                trustStore.setCertificateEntry(CLIENT_ALIAS_PREFIX + index, certificate)
            }
            val trustStorePath = createTrustStorePath()
            Files.newOutputStream(trustStorePath).use { output ->
                trustStore.store(output, storePassword.toCharArray())
            }
            System.setProperty(TRUST_STORE_PROPERTY, trustStorePath.toString())
            System.setProperty(TRUST_STORE_PASSWORD_PROPERTY, storePassword)
            System.setProperty(TRUST_STORE_TYPE_PROPERTY, TRUST_STORE_TYPE)
        } catch (e: GeneralSecurityException) {
            throw ConfigErrorException(TRUST_STORE_FAILURE_MESSAGE, e)
        }
    }

    private fun createTrustStorePath(): Path {
        // createTempDirectory gives access to the owner only.
        val directory = Files.createTempDirectory("destination-postgres-ssl")
        val trustStorePath = directory.resolve("truststore.jks")
        // Files registered later are deleted first, so the directory is empty when it is deleted.
        directory.toFile().deleteOnExit()
        trustStorePath.toFile().deleteOnExit()
        return trustStorePath
    }

    private fun parseCaCertificates(pem: String): List<Certificate> =
        parseCertificatesOrEmpty(pem).ifEmpty {
            throw ConfigErrorException(INVALID_CA_CERTIFICATE_MESSAGE)
        }

    // The parser exception is dropped so that no part of a certificate reaches the logs.
    private fun parseCertificatesOrEmpty(pem: String): List<Certificate> =
        try {
            CertificateFactory.getInstance("X.509")
                .generateCertificates(pem.byteInputStream(Charsets.UTF_8))
                .toList()
        } catch (e: CertificateException) {
            emptyList()
        }

    private fun generatePassword(): String {
        val random = SecureRandom()
        return (1..GENERATED_PASSWORD_LENGTH)
            .map { PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)] }
            .joinToString("")
    }
}
