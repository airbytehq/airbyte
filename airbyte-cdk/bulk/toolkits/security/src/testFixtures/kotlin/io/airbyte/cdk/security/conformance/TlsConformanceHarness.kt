/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture

/** The side of a connector pair. */
enum class Side {
    SOURCE,
    DESTINATION,
}

/**
 * What the suite asks a harness to put into a configuration, next to the mode and the connection
 * values of the fixture.
 */
data class TlsInputs(
    /** The CA certificate setting, for a mode that takes one. */
    val caCertificatePem: String? = null,
    /** The client certificate setting: the certificate, then its intermediates. */
    val clientCertificatePem: String? = null,
    /** The client key setting, in one of the PEM forms. */
    val clientKeyPem: String? = null,
    /** The passphrase of [clientKeyPem], when that key is encrypted. */
    val clientKeyPassphrase: String? = null,
    /**
     * True for a configuration that names an SSH tunnel method. The tunnel does not have to exist:
     * the suite only looks at how the operation ends.
     */
    val sshTunnel: Boolean = false,
    /** Parameters for the free-form parameter setting of the connector, when it has one. */
    val extraParameters: Map<String, String> = emptyMap(),
    /** True for the change data capture configuration of a connector that has one. */
    val cdc: Boolean = false,
)

/** How one operation of a connector ended, and everything it wrote. */
data class OperationResult(
    val succeeded: Boolean,
    /** The message of the config error, when the operation ended with one. */
    val configErrorMessage: String?,
    /** Everything the operation wrote: messages and log lines. */
    val output: String,
)

/**
 * A case a connector does not pass yet. The suite reports such a case as a gap while it fails, and
 * fails when it passes, so that the list only shrinks.
 */
data class KnownGap(
    /** The id of the case: `<mode>/<case>`. */
    val caseId: String,
    val reason: String,
    /** Where the work to close the gap is tracked. */
    val trackingUrl: String,
)

/**
 * What a connector supplies to [TlsConformanceTest].
 *
 * Rules an implementation must know:
 * - [run] and [query] build the configuration of the connector anew on each call, the way a new
 *   process of the connector does. After each call the suite closes `PrivateMaterialFiles.process`,
 *   as the end of that process would, so a file of an earlier call no longer exists.
 * - [run] reports how the operation ended and does not throw for a failed operation.
 * - Give the driver a connect timeout: a case that expects a refusal must not wait for long.
 */
interface TlsConformanceHarness {
    val side: Side

    /**
     * The operations of this connector: `check`, `discover`, `read` for a source; `check`, `write`
     * for a destination. `check` must be one of them.
     */
    val operations: List<String>

    /**
     * Starts the database and prepares what `read` or `write` needs. The suite closes the fixture.
     */
    fun startDatabase(authority: TestCertificateAuthority): TlsDatabaseFixture

    /** The connector configuration JSON for [mode] against [fixture]. */
    fun config(mode: String, fixture: TlsDatabaseFixture, inputs: TlsInputs): String

    /**
     * Runs one operation through the entry point of the connector, with the feature flag of Airbyte
     * Cloud when [cloud] is true. [ConnectorOperations] does this for a connector on the CDK.
     */
    fun run(operation: String, config: String, cloud: Boolean): OperationResult

    /**
     * Runs [sql] through the path the connector itself uses to open connections and returns the
     * first column of the first row as text.
     *
     * @param cloud true to build the configuration as on Airbyte Cloud.
     * @throws Exception when the connection cannot be opened.
     */
    fun query(config: String, sql: String, cloud: Boolean = false): String

    /**
     * Values in [config] and in the built configuration that must never be printed: passwords and
     * the like. Each value must be long enough not to show in an output by chance. The suite adds
     * the client key, its passphrase and the generated passwords of the toolkit itself.
     */
    fun secretsIn(config: String): List<String>

    /** A user parameter that would turn encryption off, if the connector has such a field. */
    val downgradeParameter: Pair<String, String>?

    /** True when the connector has a change-data-capture read path to cover. */
    val hasCdc: Boolean

    /** The cases this connector does not pass yet. Empty for a connector that conforms. */
    val knownGaps: Set<KnownGap>

    companion object {
        /** The operation that every connector has, and that the suite uses to try a connection. */
        const val CHECK: String = "check"

        /** The operation of the change data capture case. */
        const val READ: String = "read"
    }
}
