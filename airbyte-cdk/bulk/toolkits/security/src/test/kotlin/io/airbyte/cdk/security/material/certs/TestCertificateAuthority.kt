/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material.certs

import io.airbyte.cdk.security.pem.PemTestSupport
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.concurrent.atomic.AtomicLong
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/*
 * A small certificate authority for the tests of this module's main code.
 *
 * It has the names and signatures of the certificate fixtures of the toolkit
 * (`io.airbyte.cdk.security.certs`), so that these tests can move to those fixtures by changing an
 * import. Keys and certificates are generated in the JVM for each run; nothing is read from or
 * written to the repository.
 */

enum class KeyAlgorithm {
    RSA_2048,
    EC_P256,
    ED25519,
}

enum class KeyFormat {
    PKCS8,
    PKCS1,
    SEC1,
    PKCS8_ENCRYPTED,
    LEGACY_ENCRYPTED,
}

/** A certificate authority created at test time. */
class TestCertificateAuthority
private constructor(
    private val name: String,
    algorithm: KeyAlgorithm,
    private val parent: TestCertificateAuthority?,
) {
    constructor(
        name: String = "Test CA",
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ) : this(name, algorithm, null)

    private val keyPair: KeyPair = generate(algorithm)
    private val subject = X500Name("CN=$name")
    private val certificate: X509Certificate =
        (parent ?: this).sign(
            subject,
            keyPair,
            Instant.now().minus(1, ChronoUnit.HOURS),
            Instant.now().plus(1, ChronoUnit.DAYS),
            isAuthority = true,
            names = emptyList(),
            issuerKey = (parent ?: this).keyPair,
            issuer = parent?.subject ?: subject,
        )

    val certificatePem: String = PemTestSupport.pem("CERTIFICATE", certificate.encoded)

    /** This authority's certificate and those of the authorities above it, except the root. */
    private val intermediates: List<X509Certificate> =
        if (parent == null) emptyList() else listOf(certificate) + parent.intermediates

    fun server(
        dnsNames: List<String>,
        ipAddresses: List<String> = emptyList(),
        notBefore: Instant = Instant.now().minus(1, ChronoUnit.HOURS),
        notAfter: Instant = Instant.now().plus(1, ChronoUnit.DAYS),
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ): TestIdentity {
        val names =
            dnsNames.map { GeneralName(GeneralName.dNSName, it) } +
                ipAddresses.map { GeneralName(GeneralName.iPAddress, it) }
        val commonName = dnsNames.firstOrNull() ?: ipAddresses.first()
        return issue(commonName, algorithm, notBefore, notAfter, names)
    }

    fun client(commonName: String, algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256): TestIdentity =
        issue(
            commonName,
            algorithm,
            Instant.now().minus(1, ChronoUnit.HOURS),
            Instant.now().plus(1, ChronoUnit.DAYS),
            emptyList(),
        )

    fun intermediate(name: String): TestCertificateAuthority =
        TestCertificateAuthority(name, KeyAlgorithm.EC_P256, this)

    private fun issue(
        commonName: String,
        algorithm: KeyAlgorithm,
        notBefore: Instant,
        notAfter: Instant,
        names: List<GeneralName>,
    ): TestIdentity {
        val keys = generate(algorithm)
        val leaf =
            sign(
                X500Name("CN=$commonName"),
                keys,
                notBefore,
                notAfter,
                false,
                names,
                keyPair,
                subject,
            )
        return TestIdentity(keys, leaf, intermediates)
    }

    private fun sign(
        subject: X500Name,
        subjectKeys: KeyPair,
        notBefore: Instant,
        notAfter: Instant,
        isAuthority: Boolean,
        names: List<GeneralName>,
        issuerKey: KeyPair,
        issuer: X500Name,
    ): X509Certificate {
        val builder =
            JcaX509v3CertificateBuilder(
                issuer,
                BigInteger.valueOf(SERIAL.incrementAndGet()),
                Date.from(notBefore),
                Date.from(notAfter),
                subject,
                subjectKeys.public,
            )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(isAuthority))
        val usage =
            if (isAuthority) KeyUsage.keyCertSign or KeyUsage.cRLSign else KeyUsage.digitalSignature
        builder.addExtension(Extension.keyUsage, true, KeyUsage(usage))
        if (names.isNotEmpty()) {
            builder.addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(names.toTypedArray()),
            )
        }
        val signatureAlgorithm =
            when (issuerKey.private.algorithm) {
                "RSA" -> "SHA256withRSA"
                "EC" -> "SHA256withECDSA"
                else -> "Ed25519"
            }
        val signer = JcaContentSignerBuilder(signatureAlgorithm).build(issuerKey.private)
        return JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }

    private companion object {
        val SERIAL = AtomicLong(System.nanoTime())

        fun generate(algorithm: KeyAlgorithm): KeyPair =
            when (algorithm) {
                KeyAlgorithm.RSA_2048 ->
                    KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
                KeyAlgorithm.EC_P256 ->
                    KeyPairGenerator.getInstance("EC").apply {
                        initialize(ECGenParameterSpec("secp256r1"))
                    }
                KeyAlgorithm.ED25519 -> KeyPairGenerator.getInstance("Ed25519")
            }.generateKeyPair()
    }
}

/** A key pair with the certificate that an authority issued for it. */
class TestIdentity
internal constructor(
    private val keyPair: KeyPair,
    val certificate: X509Certificate,
    private val intermediates: List<X509Certificate>,
) {
    val certificatePem: String = PemTestSupport.pem("CERTIFICATE", certificate.encoded)

    /** The certificate followed by its intermediates, leaf first. */
    val chainPem: String =
        (listOf(certificate) + intermediates).joinToString("") {
            PemTestSupport.pem("CERTIFICATE", it.encoded)
        }

    fun keyPem(format: KeyFormat = KeyFormat.PKCS8, passphrase: String? = null): String {
        val pkcs8 = keyPair.private.encoded
        val algorithm = keyPair.private.algorithm
        fun traditional(): Pair<String, ByteArray> =
            when (algorithm) {
                "RSA" -> "RSA PRIVATE KEY" to PemTestSupport.pkcs1(pkcs8)
                "EC" -> "EC PRIVATE KEY" to PemTestSupport.sec1(pkcs8)
                else -> throw IllegalArgumentException("$algorithm keys have no $format form")
            }
        fun passphraseChars(): CharArray =
            requireNotNull(passphrase) { "$format needs a passphrase" }.toCharArray()
        return when (format) {
            KeyFormat.PKCS8 -> PemTestSupport.pem("PRIVATE KEY", pkcs8)
            KeyFormat.PKCS1 -> {
                require(algorithm == "RSA") { "PKCS#1 is the format of RSA keys" }
                traditional().let { (label, der) -> PemTestSupport.pem(label, der) }
            }
            KeyFormat.SEC1 -> {
                require(algorithm == "EC") { "SEC1 is the format of EC keys" }
                traditional().let { (label, der) -> PemTestSupport.pem(label, der) }
            }
            KeyFormat.PKCS8_ENCRYPTED -> PemTestSupport.encryptPkcs8(pkcs8, passphraseChars())
            KeyFormat.LEGACY_ENCRYPTED ->
                traditional().let { (label, der) ->
                    PemTestSupport.encryptLegacy(label, der, passphraseChars())
                }
        }
    }
}
