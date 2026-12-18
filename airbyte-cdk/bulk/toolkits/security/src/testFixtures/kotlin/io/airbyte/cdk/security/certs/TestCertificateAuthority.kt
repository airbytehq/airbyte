/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.certs

import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509v3CertificateBuilder

/**
 * A certificate authority created at test time. Nothing is read from or written to the repository:
 * every key is generated in the JVM when the object is created, so two instances never share a key,
 * also when they share a name.
 *
 * The authority certificate is valid from one hour before its creation until 30 days after it. A
 * certificate that [server] or [client] issues carries the extensions a TLS peer checks: basic
 * constraints, key usage, extended key usage, and the key identifiers of subject and issuer.
 */
class TestCertificateAuthority
private constructor(
    private val issuer: CertificateIssuer,
    /** The self-signed certificate at the top: of this authority, or of the one it comes from. */
    private val root: X509Certificate,
) {
    private constructor(issuer: CertificateIssuer) : this(issuer, issuer.certificate)

    constructor(
        name: String = "Test CA",
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ) : this(CertificateIssuer.selfSigned(name, algorithm))

    /**
     * The certificate of this authority: self-signed, or signed by the parent of an intermediate.
     */
    val certificate: X509Certificate
        get() = issuer.certificate

    /** [certificate] as PEM text. */
    val certificatePem: String = PemText.certificate(issuer.certificate)

    /**
     * The self-signed certificate above this authority, as PEM text: [certificatePem] for an
     * authority that was not made with [intermediate]. A peer that trusts it accepts every identity
     * of this authority that is presented with its [TestIdentity.chainPem], also a peer that does
     * not take the certificate of an intermediate authority as a trust anchor.
     */
    val rootCertificatePem: String = PemText.certificate(root)

    /**
     * A server identity with the given subject alternative names. The common name is the first DNS
     * name, or the first IP address when there is no DNS name.
     *
     * @param ipAddresses IPv4 or IPv6 literals, without brackets.
     * @param notAfter a value in the past gives an expired certificate.
     */
    fun server(
        dnsNames: List<String>,
        ipAddresses: List<String> = emptyList(),
        notBefore: Instant = Instant.now().minus(1, ChronoUnit.HOURS),
        notAfter: Instant = Instant.now().plus(1, ChronoUnit.DAYS),
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ): TestIdentity {
        val commonName =
            dnsNames.firstOrNull()
                ?: ipAddresses.firstOrNull()
                ?: throw IllegalArgumentException(
                    "A server certificate needs a DNS name or an IP address",
                )
        val names =
            dnsNames.map { GeneralName(GeneralName.dNSName, it) } +
                ipAddresses.map { GeneralName(GeneralName.iPAddress, it) }
        return leaf(commonName, algorithm, notBefore, notAfter, KeyPurposeId.id_kp_serverAuth) {
            it.addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(names.toTypedArray()),
            )
        }
    }

    /** A client identity whose subject is `CN=<commonName>`, valid for one day. */
    fun client(
        commonName: String,
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ): TestIdentity =
        leaf(
            commonName,
            algorithm,
            Instant.now().minus(1, ChronoUnit.HOURS),
            Instant.now().plus(1, ChronoUnit.DAYS),
            KeyPurposeId.id_kp_clientAuth,
        ) {}

    /**
     * An authority whose certificate this authority signs. The identities it issues list its
     * certificate, and those of further intermediates above it, in [TestIdentity.chainPem]; the
     * root certificate is never part of a chain.
     */
    fun intermediate(
        name: String,
        algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
    ): TestCertificateAuthority {
        val key = TestKey.generate(algorithm)
        val certificate =
            issuer.issue(
                name,
                key.pair.public,
                Instant.now().minus(1, ChronoUnit.HOURS),
                Instant.now().plus(CertificateIssuer.AUTHORITY_VALIDITY_DAYS, ChronoUnit.DAYS),
            ) {
                CertificateIssuer.authorityExtensions(it)
            }
        return TestCertificateAuthority(
            CertificateIssuer(key, certificate, listOf(certificate) + issuer.intermediates),
            root,
        )
    }

    override fun toString(): String =
        "TestCertificateAuthority(${issuer.certificate.subjectX500Principal.name})"

    private fun leaf(
        commonName: String,
        algorithm: KeyAlgorithm,
        notBefore: Instant,
        notAfter: Instant,
        purpose: KeyPurposeId,
        moreExtensions: (X509v3CertificateBuilder) -> Unit,
    ): TestIdentity {
        val key = TestKey.generate(algorithm)
        val certificate =
            issuer.issue(commonName, key.pair.public, notBefore, notAfter) {
                it.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
                it.addExtension(Extension.keyUsage, true, KeyUsage(key.leafKeyUsage))
                it.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(purpose))
                moreExtensions(it)
            }
        return TestIdentity(key, certificate, issuer.intermediates)
    }

    companion object {
        /**
         * The `EC PARAMETERS` block that some tools write in front of a [KeyFormat.SEC1] key of
         * [KeyAlgorithm.EC_P256]. A test prepends it to [TestIdentity.keyPem] to get that form.
         */
        const val EC_P256_PARAMETERS_PEM: String =
            "-----BEGIN EC PARAMETERS-----\nBggqhkjOPQMBBw==\n-----END EC PARAMETERS-----\n"
    }
}
