/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.fixtures

import java.net.ServerSocket

/**
 * Host ports for a container that must keep its port when it restarts, so that the fixture binds it
 * to a port that it chooses itself.
 */
internal object HostPorts {
    const val ATTEMPTS = 5
    private const val MAXIMUM_CAUSES = 20

    /** What the container runtimes say when a host port is in use. */
    private val TAKEN =
        listOf("port is already allocated", "address already in use", "ports are not available")

    /** A port of this machine that is free now. */
    fun free(): Int = ServerSocket(0).use { it.localPort }

    /**
     * Runs [start] with a port of [freePort]. The port is free when it is chosen, and another
     * process can take it before the container is bound to it. [start] then fails with the message
     * of the container runtime for a port in use, and runs again with the next port, [ATTEMPTS]
     * times at most. Every other failure of [start] is thrown as it is.
     */
    fun <T> startOn(freePort: () -> Int = ::free, start: (port: Int) -> T): T {
        var attempt = 1
        while (true) {
            try {
                return start(freePort())
            } catch (e: RuntimeException) {
                if (attempt >= ATTEMPTS || !taken(e)) throw e
                attempt++
            }
        }
    }

    /** True when [error] or one of its causes says that a host port was not free. */
    fun taken(error: Throwable): Boolean =
        generateSequence(error) { it.cause }
            .take(MAXIMUM_CAUSES)
            .mapNotNull { it.message }
            .any { message -> TAKEN.any { message.contains(it, ignoreCase = true) } }
}
