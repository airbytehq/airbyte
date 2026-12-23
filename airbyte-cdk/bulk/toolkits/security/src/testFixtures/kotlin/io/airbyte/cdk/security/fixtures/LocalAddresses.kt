/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

/** The addresses under which this machine is reached from outside its loopback interface. */
internal object LocalAddresses {
    /**
     * The IPv4 addresses of the network interfaces that are up, without loopback and link-local
     * addresses, sorted. Empty for a machine without a network.
     */
    fun nonLoopback(): List<String> =
        try {
            NetworkInterface.networkInterfaces()
                .filter { usable(it) }
                .flatMap { it.inetAddresses() }
                .filter { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                .map { it.hostAddress }
                .distinct()
                .sorted()
                .toList()
        } catch (_: SocketException) {
            emptyList()
        }

    private fun usable(networkInterface: NetworkInterface): Boolean =
        try {
            networkInterface.isUp && !networkInterface.isLoopback
        } catch (_: SocketException) {
            false
        }
}
