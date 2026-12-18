/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import java.security.cert.X509Certificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The names of the server certificates of a fixture, and the choice of its host port. */
class ServerIdentitiesTest {
    private val authority = TestCertificateAuthority()

    @Test
    fun `each IPv4 address of the valid certificate is an IP address name and a DNS name`() {
        for (host in listOf("localhost", "10.20.30.40", "database.example.com")) {
            val identities = ServerIdentities(authority, host)
            val addresses: List<String> =
                (listOf("127.0.0.1") +
                        LocalAddresses.nonLoopback() +
                        listOf(host).filter { IPV4.matches(it) })
                    .distinct()
            for (certificate in WITH_THE_NAMES_OF_VALID) {
                val names: Set<Pair<Int, String>> = names(identities[certificate].certificate)
                for (address in addresses) {
                    assertTrue(IP_ADDRESS to address in names, "$certificate $address: $names")
                    assertTrue(DNS_NAME to address in names, "$certificate $address: $names")
                }
                assertTrue(DNS_NAME to "localhost" in names, "$names")
                // An IPv6 address is an IP address name only: its text is not a DNS name.
                assertTrue(IP_ADDRESS to "0:0:0:0:0:0:0:1" in names, "$names")
                assertFalse(names.any { it.first == DNS_NAME && ':' in it.second }, "$names")
                if (!IPV4.matches(host)) assertTrue(DNS_NAME to host in names, "$names")
            }
            assertEquals(
                setOf(DNS_NAME to ServerIdentities.WRONG_HOST_NAME),
                names(identities[ServerCertificate.WRONG_HOST].certificate),
            )
        }
    }

    @Test
    fun `a host port that was taken in the meantime is replaced by the next one`() {
        val ports = ArrayDeque(listOf(1001, 1002, 1003))
        val tried = mutableListOf<Int>()
        val messages =
            ArrayDeque(
                listOf(
                    "Bind for 0.0.0.0:1001 failed: port is already allocated",
                    "listen tcp 0.0.0.0:1002: bind: address already in use",
                ),
            )
        val started: String =
            HostPorts.startOn({ ports.removeFirst() }) { port ->
                tried += port
                messages.removeFirstOrNull()?.let {
                    // As a container runtime reports it: in a cause of the error.
                    throw IllegalStateException("Container startup failed", RuntimeException(it))
                }
                "started on $port"
            }
        assertEquals("started on 1003", started)
        assertEquals(listOf(1001, 1002, 1003), tried)
    }

    @Test
    fun `another failure of the start is not tried again, and a port in use not for ever`() {
        var starts = 0
        val other =
            assertThrows(IllegalStateException::class.java) {
                HostPorts.startOn({ 1001 }) {
                    starts++
                    throw IllegalStateException("the image does not exist")
                }
            }
        assertEquals("the image does not exist", other.message)
        assertEquals(1, starts)

        starts = 0
        assertThrows(IllegalStateException::class.java) {
            HostPorts.startOn({ 1001 }) {
                starts++
                throw IllegalStateException("Ports are not available: exposing port TCP")
            }
        }
        assertEquals(HostPorts.ATTEMPTS, starts)
    }

    private fun names(certificate: X509Certificate): Set<Pair<Int, String>> =
        certificate.subjectAlternativeNames.map { (it[0] as Int) to (it[1] as String) }.toSet()

    private companion object {
        const val DNS_NAME = 2
        const val IP_ADDRESS = 7
        val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
        val WITH_THE_NAMES_OF_VALID =
            listOf(ServerCertificate.VALID, ServerCertificate.EXPIRED, ServerCertificate.OTHER_CA)
    }
}
