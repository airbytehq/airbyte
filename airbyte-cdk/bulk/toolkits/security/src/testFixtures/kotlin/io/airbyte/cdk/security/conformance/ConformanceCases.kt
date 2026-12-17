/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.nio.file.Path

/** The names of the cases. The id of a case is `<mode>/<name>`. */
internal object ConformanceCases {
    const val CONNECTS = "connects"
    const val TLS_REQUIRED = "tls-required"
    const val VERIFY_CHAIN = "verify-chain"
    const val VERIFY_EXPIRED = "verify-expired"
    const val VERIFY_HOST = "verify-host"
    const val CLIENT_CERTIFICATE = "client-certificate"
    const val CLOUD_RULE = "cloud-rule"
    const val CLOUD_DOWNGRADE = "cloud-downgrade"
    const val FILES = "files"
    const val SECRETS = "secrets"
    const val CDC = "cdc"

    fun id(mode: String, name: String): String = "$mode/$name"

    fun cloudRule(operation: String): String = "$CLOUD_RULE/$operation"

    /** The position of a case name in the result matrix. A name of another kind comes last. */
    fun rank(name: String): Int {
        val position: Int = ORDER.indexOf(name.substringBefore('/'))
        return if (position < 0) ORDER.size else position
    }

    private val ORDER =
        listOf(
            CONNECTS,
            TLS_REQUIRED,
            VERIFY_CHAIN,
            VERIFY_EXPIRED,
            VERIFY_HOST,
            CLIENT_CERTIFICATE,
            CLOUD_RULE,
            CLOUD_DOWNGRADE,
            FILES,
            SECRETS,
            CDC,
        )
}

/** One case of one mode, with what its steps found. */
internal class ConformanceCase(val id: String, val mode: TlsModeContract) {
    val failures = mutableListOf<String>()
    val skips = mutableListOf<String>()
    var ran: Boolean = false

    override fun toString(): String = id
}

/** What a run of the suite found. */
internal class SuiteReport(
    val result: TlsConformanceResult,
    /** Case id to everything that the case found, for the cases that did not pass. */
    val findings: Map<String, String>,
    /** The known gaps that name no case of the suite. */
    val unknownGaps: List<KnownGap>,
    /** The result file. */
    val file: Path,
    /** How many times the suite changed a setting of the server. */
    val serverChanges: Int,
    /** How many times the suite called `run` or `query` of the harness. */
    val harnessCalls: Int,
    val millis: Long,
)
