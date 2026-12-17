/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import java.security.SignatureException
import java.security.cert.X509Certificate
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Checks that [certificate], as a server presented it, is the one [expected] stands for.
 *
 * @param authority the trusted CA of the fixture.
 * @param host the host of the fixture.
 */
internal fun assertPresents(
    expected: ServerCertificate,
    certificate: X509Certificate,
    authority: TestCertificateAuthority,
    host: String,
) {
    val names = certificate.subjectAlternativeNames.map { it[1] as String }.toSet()
    val signedByTrustedCa =
        try {
            certificate.verify(authority.certificate.publicKey)
            true
        } catch (e: SignatureException) {
            false
        }
    val ended = certificate.notAfter.toInstant()
    val actual =
        when {
            !signedByTrustedCa -> ServerCertificate.OTHER_CA
            ended.isBefore(Instant.now()) -> ServerCertificate.EXPIRED
            names == setOf("other.invalid") -> ServerCertificate.WRONG_HOST
            else -> ServerCertificate.VALID
        }
    assertEquals(expected, actual)
    if (expected != ServerCertificate.WRONG_HOST) {
        assertTrue(names.containsAll(setOf("localhost", "127.0.0.1", "0:0:0:0:0:0:0:1")), "$names")
        assertTrue(host in names, "$names")
    }
    if (expected == ServerCertificate.EXPIRED) {
        assertTrue(ended.isAfter(Instant.now().minusSeconds(TWO_HOURS)), "ended $ended")
    } else {
        certificate.checkValidity()
    }
}

private const val TWO_HOURS = 2 * 3600L
