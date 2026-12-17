/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** A generated key pair and what the certificate code needs to know about its algorithm. */
internal class TestKey(val algorithm: KeyAlgorithm, val pair: KeyPair) {
    val signatureAlgorithm: String
        get() =
            when (algorithm) {
                KeyAlgorithm.RSA_2048 -> "SHA256withRSA"
                KeyAlgorithm.EC_P256 -> "SHA256withECDSA"
                KeyAlgorithm.ED25519 -> "Ed25519"
            }

    /** Key usage bits of an end-entity certificate with this key. */
    val leafKeyUsage: Int
        get() =
            when (algorithm) {
                KeyAlgorithm.RSA_2048 -> KeyUsage.digitalSignature or KeyUsage.keyEncipherment
                KeyAlgorithm.EC_P256 -> KeyUsage.digitalSignature or KeyUsage.keyAgreement
                KeyAlgorithm.ED25519 -> KeyUsage.digitalSignature
            }

    companion object {
        fun generate(algorithm: KeyAlgorithm): TestKey {
            val generator =
                when (algorithm) {
                    KeyAlgorithm.RSA_2048 ->
                        KeyPairGenerator.getInstance("RSA").apply { initialize(2048, RANDOM) }
                    KeyAlgorithm.EC_P256 ->
                        KeyPairGenerator.getInstance("EC").apply {
                            initialize(ECGenParameterSpec("secp256r1"), RANDOM)
                        }
                    KeyAlgorithm.ED25519 -> KeyPairGenerator.getInstance("Ed25519")
                }
            return TestKey(algorithm, generator.generateKeyPair())
        }
    }
}

/**
 * Signs certificates with the key of one authority. All cryptography runs on the providers the JDK
 * installs by default; BouncyCastle only builds the structures.
 */
internal class CertificateIssuer(
    private val key: TestKey,
    val certificate: X509Certificate,
    /** The authority certificates below the root that lead to [certificate], nearest first. */
    val intermediates: List<X509Certificate>,
) {
    fun issue(
        commonName: String,
        publicKey: PublicKey,
        notBefore: Instant,
        notAfter: Instant,
        extensions: (X509v3CertificateBuilder) -> Unit,
    ): X509Certificate {
        val builder =
            JcaX509v3CertificateBuilder(
                certificate,
                serialNumber(),
                Date.from(notBefore),
                Date.from(notAfter),
                name(commonName),
                publicKey,
            )
        val identifiers = JcaX509ExtensionUtils()
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            identifiers.createSubjectKeyIdentifier(publicKey),
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier,
            false,
            identifiers.createAuthorityKeyIdentifier(certificate.publicKey),
        )
        extensions(builder)
        return sign(builder, key)
    }

    companion object {
        const val AUTHORITY_VALIDITY_DAYS = 30L

        fun selfSigned(name: String, algorithm: KeyAlgorithm): CertificateIssuer {
            val key = TestKey.generate(algorithm)
            val subject = name(name)
            val builder =
                JcaX509v3CertificateBuilder(
                    subject,
                    serialNumber(),
                    Date.from(Instant.now().minus(1, ChronoUnit.HOURS)),
                    Date.from(Instant.now().plus(AUTHORITY_VALIDITY_DAYS, ChronoUnit.DAYS)),
                    subject,
                    key.pair.public,
                )
            builder.addExtension(
                Extension.subjectKeyIdentifier,
                false,
                JcaX509ExtensionUtils().createSubjectKeyIdentifier(key.pair.public),
            )
            authorityExtensions(builder)
            return CertificateIssuer(key, sign(builder, key), emptyList())
        }

        fun authorityExtensions(builder: X509v3CertificateBuilder) {
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            builder.addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign),
            )
        }

        private fun sign(builder: X509v3CertificateBuilder, key: TestKey): X509Certificate {
            val signer = JcaContentSignerBuilder(key.signatureAlgorithm).build(key.pair.private)
            return JcaX509CertificateConverter().getCertificate(builder.build(signer))
        }

        private fun name(commonName: String): X500Name =
            X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, commonName).build()

        private fun serialNumber(): BigInteger = BigInteger(SERIAL_NUMBER_BITS, RANDOM)

        private const val SERIAL_NUMBER_BITS = 127
    }
}

/** One generator for keys, serial numbers, salts and initialization vectors. */
internal val RANDOM = SecureRandom()
