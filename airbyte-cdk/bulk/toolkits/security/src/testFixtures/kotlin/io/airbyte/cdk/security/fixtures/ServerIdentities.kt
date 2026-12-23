/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The server identities of a fixture, one for each [ServerCertificate], created up front. */
internal class ServerIdentities(
    authority: TestCertificateAuthority,
    /** The host on which the test reaches the server: a name or an IP address literal. */
    host: String,
    algorithm: KeyAlgorithm = KeyAlgorithm.EC_P256,
) {
    private val identities: Map<ServerCertificate, TestIdentity>

    init {
        val literal = host.removeSurrounding("[", "]")
        val hostIsAddress = IPV4.matches(literal) || ':' in literal
        val dnsNames = listOfNotNull("localhost", host.takeUnless { hostIsAddress }).distinct()
        // The addresses of this machine other than loopback reach the server too: its port is
        // published on every interface. A test of a deployment that refuses a loopback host
        // connects to one of them.
        val addresses =
            (listOfNotNull("127.0.0.1", "::1", literal.takeIf { hostIsAddress }) +
                    LocalAddresses.nonLoopback())
                .distinct()
        // Some drivers compare the host of a connection with the common name and the DNS names
        // of the certificate only, also when the host is an address. The IPv4 addresses are
        // therefore DNS names too; the text of an IPv6 address is not one.
        val names = dnsNames + addresses.filter { IPV4.matches(it) }
        val otherAuthority = TestCertificateAuthority("Unknown Test CA")
        identities =
            mapOf(
                ServerCertificate.VALID to
                    authority.server(names, addresses, algorithm = algorithm),
                ServerCertificate.WRONG_HOST to
                    authority.server(listOf(WRONG_HOST_NAME), algorithm = algorithm),
                ServerCertificate.EXPIRED to
                    authority.server(
                        names,
                        addresses,
                        notBefore = Instant.now().minus(2, ChronoUnit.DAYS),
                        notAfter = Instant.now().minus(1, ChronoUnit.HOURS),
                        algorithm = algorithm,
                    ),
                ServerCertificate.OTHER_CA to
                    otherAuthority.server(names, addresses, algorithm = algorithm),
            )
    }

    operator fun get(certificate: ServerCertificate): TestIdentity =
        identities.getValue(certificate)

    companion object {
        const val WRONG_HOST_NAME = "other.invalid"
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** The directory name of a certificate inside a container. */
        fun directory(certificate: ServerCertificate): String =
            certificate.name.lowercase().replace('_', '-')
    }
}
