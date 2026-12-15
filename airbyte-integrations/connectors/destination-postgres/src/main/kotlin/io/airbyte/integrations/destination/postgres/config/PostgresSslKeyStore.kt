/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.config

import io.airbyte.cdk.ConfigErrorException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Provider
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.util.UUID
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo

/**
 * Builds the pgjdbc SSL properties for the `verify-ca` and `verify-full` modes. The CA certificate
 * file and the client key store are created in this process with the JDK and BouncyCastle APIs.
 *
 * This is a connector-local port of what source-postgres does in
 * `PostgresSourceConfiguration.jdbcProperties()` with the Bulk CDK's
 * `io.airbyte.cdk.jdbc.SSLCertificateUtils`. It is meant to be replaced by the shared Bulk CDK
 * security toolkit once that exists.
 */
internal object PostgresSslKeyStore {
    const val SSL_MODE = "sslmode"
    const val SSL_FACTORY = "sslfactory"
    const val SSL_ROOT_CERT = "sslrootcert"
    const val SSL_KEY = "sslkey"
    const val SSL_PASSWORD = "sslpassword"

    /** The pgjdbc factory that reads `sslrootcert`, `sslkey` and `sslpassword`. */
    const val LIBPQ_FACTORY = "org.postgresql.ssl.LibPQFactory"

    /** pgjdbc only reads the key entry with this alias from a PKCS12 `sslkey`. */
    const val KEY_STORE_ENTRY_ALIAS = "user"

    /** pgjdbc selects its PKCS12 key manager from this file extension. */
    private const val KEY_STORE_FILE_SUFFIX = ".p12"
    private const val PKCS_12 = "PKCS12"
    private const val X509 = "X.509"
    private val PRINTABLE_ASCII = ' '..'~'

    // Used as an instance and never registered with java.security.Security.
    private val bouncyCastle: Provider by lazy { BouncyCastleProvider() }

    /**
     * Returns the data source properties for a certificate-verifying SSL mode.
     *
     * - `sslmode` and `sslfactory` are always set.
     * - `sslrootcert` (a temporary PEM file) and `sslpassword` are set when [caCertificate] is not
     *   blank.
     * - `sslkey` (a temporary PKCS12 key store) is also set when both [clientCertificate] and
     *   [clientKey] are not blank.
     *
     * [clientKeyPassword] protects the key store, and decrypts [clientKey] when that key is
     * encrypted. A random password is generated when it is null or empty.
     */
    fun verifyingSslParams(
        mode: String,
        caCertificate: String?,
        clientCertificate: String? = null,
        clientKey: String? = null,
        clientKeyPassword: String? = null,
    ): Map<String, String> {
        // The factory is set explicitly so that these properties are the ones the driver reads,
        // whatever factory a custom JDBC parameter names.
        val params = mutableMapOf(SSL_MODE to mode, SSL_FACTORY to LIBPQ_FACTORY)
        if (caCertificate.isNullOrBlank()) {
            return params
        }
        val password: String =
            clientKeyPassword.takeUnless { it.isNullOrEmpty() } ?: UUID.randomUUID().toString()
        params[SSL_PASSWORD] = password
        params[SSL_ROOT_CERT] = saveCaCertificate(caCertificate).toString()

        if (clientCertificate.isNullOrBlank() || clientKey.isNullOrBlank()) {
            return params
        }
        params[SSL_KEY] = saveClientKeyStore(clientCertificate, clientKey, password).toString()
        return params
    }

    /** Writes the CA certificate to a temporary file. pgjdbc reads the PEM content directly. */
    private fun saveCaCertificate(caCertificate: String): Path =
        try {
            val file = Files.createTempFile("ca-certificate-", ".crt")
            file.toFile().deleteOnExit()
            Files.write(file, caCertificate.toByteArray(StandardCharsets.UTF_8))
            file.toAbsolutePath()
        } catch (e: Exception) {
            throw ConfigErrorException("Failed to create the CA certificate file", e)
        }

    /** Writes a PKCS12 key store that holds the client key and its certificate chain. */
    private fun saveClientKeyStore(
        clientCertificate: String,
        clientKey: String,
        password: String,
    ): Path {
        // The JDK's PKCS12 key store, which pgjdbc reads the key from, only takes these characters.
        if (password.any { it !in PRINTABLE_ASCII }) {
            throw ConfigErrorException(
                "The client key password can only contain printable ASCII characters " +
                    "(letters, digits, punctuation and spaces) when a client certificate is set.",
            )
        }
        return try {
            val chain: Array<Certificate> = parseCertificates(clientCertificate)
            val key: PrivateKey = parsePrivateKey(clientKey, password)
            val keyStore = KeyStore.getInstance(PKCS_12)
            keyStore.load(null, null)
            keyStore.setKeyEntry(KEY_STORE_ENTRY_ALIAS, key, password.toCharArray(), chain)

            val directory = Files.createTempDirectory("ssl-keystore")
            directory.toFile().deleteOnExit()
            val file = Files.createTempFile(directory, "client-", KEY_STORE_FILE_SUFFIX)
            file.toFile().deleteOnExit()
            Files.newOutputStream(file).use { keyStore.store(it, password.toCharArray()) }
            file.toAbsolutePath()
        } catch (e: Exception) {
            throw ConfigErrorException(
                "Failed to create the key store for the client certificate. Check the client " +
                    "certificate and the client key. An encrypted client key needs its " +
                    "password in the client key password setting.",
                e,
            )
        }
    }

    private fun parseCertificates(pem: String): Array<Certificate> {
        val certificates: Collection<Certificate> =
            pem.trim().byteInputStream(StandardCharsets.UTF_8).use {
                CertificateFactory.getInstance(X509).generateCertificates(it)
            }
        require(certificates.isNotEmpty()) { "No certificate found in the client certificate" }
        return certificates.toTypedArray()
    }

    /**
     * Reads a PEM private key in the PKCS#1 / SEC1 format (`BEGIN RSA PRIVATE KEY`, `BEGIN EC
     * PRIVATE KEY`) or the PKCS#8 format (`BEGIN PRIVATE KEY`), encrypted or not.
     */
    private fun parsePrivateKey(pem: String, password: String): PrivateKey {
        val converter = JcaPEMKeyConverter().setProvider(bouncyCastle)
        PEMParser(StringReader(pem)).use { parser ->
            // An EC key file can start with a parameters block; skip everything that is not a key.
            while (true) {
                when (val pemObject = parser.readObject()) {
                    null -> throw IllegalArgumentException("No private key found in the client key")
                    is PEMKeyPair -> return converter.getPrivateKey(pemObject.privateKeyInfo)
                    is PrivateKeyInfo -> return converter.getPrivateKey(pemObject)
                    is PEMEncryptedKeyPair -> {
                        val decryptor =
                            JcePEMDecryptorProviderBuilder()
                                .setProvider(bouncyCastle)
                                .build(password.toCharArray())
                        val keyPair = pemObject.decryptKeyPair(decryptor)
                        return converter.getPrivateKey(keyPair.privateKeyInfo)
                    }
                    is PKCS8EncryptedPrivateKeyInfo -> {
                        val decryptor =
                            JceOpenSSLPKCS8DecryptorProviderBuilder()
                                .setProvider(bouncyCastle)
                                .build(password.toCharArray())
                        return converter.getPrivateKey(pemObject.decryptPrivateKeyInfo(decryptor))
                    }
                }
            }
        }
    }
}
