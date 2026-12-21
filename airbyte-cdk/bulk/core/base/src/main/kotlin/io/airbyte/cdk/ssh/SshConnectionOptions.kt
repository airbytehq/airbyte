/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

/** These can be passed in the connector configuration as additional parameters. */
data class SshConnectionOptions(
    val sessionHeartbeatInterval: Duration,
    val globalHeartbeatInterval: Duration,
    val idleTimeout: Duration,
    /**
     * How long a write to a forwarded local socket may make no progress before the tunnel closes
     * that socket. The connector reads those sockets, so a write stalls whenever the connector
     * stops reading, for instance while it waits for the destination. [ZERO] means no limit, as on
     * a direct connection.
     */
    val localForwardWriteTimeout: Duration = ZERO,
) {
    companion object {
        fun fromAdditionalProperties(map: Map<String, Any>) =
            SshConnectionOptions(
                when (val millis = map["session_heartbeat_interval"]) {
                    is Long -> millis.milliseconds
                    else -> 1_000.milliseconds
                },
                when (val millis = map["global_heartbeat_interval"]) {
                    is Long -> millis.milliseconds
                    else -> 2_000.milliseconds
                },
                when (val millis = map["idle_timeout"]) {
                    is Long -> millis.milliseconds
                    else -> ZERO
                },
                when (val millis = map["local_forward_write_timeout"]) {
                    is Number -> millis.toLong().milliseconds
                    else -> ZERO
                },
            )
    }
}
