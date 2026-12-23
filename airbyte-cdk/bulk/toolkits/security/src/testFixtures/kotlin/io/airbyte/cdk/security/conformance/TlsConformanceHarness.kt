/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import java.nio.file.Path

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
    /**
     * The message of the configuration error that the connector raised, when the operation ended
     * with one: an error that tells the user to change the configuration. Null for every other
     * failure, such as a connection that the server refuses, also when the connector reports that
     * failure to the platform as a problem of the configuration, as the CDK does for `check`.
     */
    val configErrorMessage: String?,
    /** Everything the operation wrote: messages and log lines. */
    val output: String,
)

/**
 * A case a connector does not pass yet. The suite reports such a case as a gap while it fails with
 * the finding that the gap names, and fails when it passes, so that the list only shrinks.
 *
 * A gap covers one finding, not the case: when the case also fails with a finding that does not
 * contain [finding], the case fails.
 */
data class KnownGap(
    /** The id of the case: `<mode>/<case>`. */
    val caseId: String,
    val reason: String,
    /** Where the work to close the gap is tracked. */
    val trackingUrl: String,
    /**
     * A part of the text of the finding that the gap covers, as the suite prints it for the failing
     * case: for example `a certificate for another host name`. Every finding of the case must
     * contain it.
     */
    val finding: String,
) {
    init {
        require(finding.isNotBlank()) { "The known gap of $caseId names no finding" }
    }
}

/**
 * Thrown by [TlsConformanceHarness.queryCdc] of a harness that cannot open the connection of change
 * data capture alone. The `cdc` case is then skipped with [message] as the reason.
 */
class CdcConnectionNotIsolated(
    reason: String =
        "the harness does not open the connection of change data capture alone " +
            "(TlsConformanceHarness.queryCdc), so the suite cannot tell whether that connection " +
            "verifies the server",
) : UnsupportedOperationException(reason)

/**
 * What a connector supplies to [TlsConformanceTest].
 *
 * Rules an implementation must know:
 * - [run] and [query] build the configuration of the connector anew on each call, the way a new
 *   process of the connector does. After each call the suite closes `PrivateMaterialFiles.process`,
 *   as the end of that process would, so a file of an earlier call no longer exists.
 * - [run] reports how the operation ended and does not throw for a failed operation.
 * - Give the driver a connect timeout: a case that expects a refusal must not wait for long.
 * - During each call the suite collects what the JVM writes to `System.out` and `System.err`, and
 *   looks through it for the values of [secretsIn]. A harness that runs the connector in another
 *   process returns what that process wrote in the output of its [OperationResult].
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
     * Runs [sql] on a connection that the connector opens the way its change data capture does:
     * with the properties that it builds for that path, and through no other connection. Returns
     * the first column of the first row as text.
     *
     * A source opens its main connection first in every `read`, so a `read` cannot show what the
     * connection of change data capture does on its own. The `cdc` case calls this function to see
     * that connection alone. The default says that the harness cannot do that; the `cdc` case is
     * then skipped and counts as not verified.
     *
     * @throws CdcConnectionNotIsolated when the harness cannot open that connection alone.
     * @throws Exception when the connection cannot be opened.
     */
    fun queryCdc(config: String, sql: String, cloud: Boolean = false): String =
        throw CdcConnectionNotIsolated()

    /**
     * Values in [config] and in the built configuration that must never be printed: passwords and
     * the like. Each value must be long enough not to show in an output by chance. The suite adds
     * the client key, its passphrase and the generated passwords of the toolkit itself.
     *
     * The suite looks for each value as it is and in the form that it has inside a JSON string,
     * where a quote, a backslash and a line break are written with a backslash. Of a value with
     * line breaks it also looks for each line of 16 characters or more.
     */
    fun secretsIn(config: String): List<String>

    /**
     * Directories, next to the working directory, in which no call may leave a new file: for
     * example a directory of its own that the connector writes temporary files to. Empty by
     * default.
     *
     * Name only a directory that nothing else writes to while the suite runs. The temporary
     * directory of the machine is not such a directory: other processes create files in it.
     */
    val watchedDirectories: List<Path>
        get() = emptyList()

    /**
     * A user parameter that would turn encryption off, if the connector has a setting for free-form
     * parameters; else null. The `cloud-downgrade` case puts it into [TlsInputs.extraParameters]
     * and passes when the connector refuses the configuration with a configuration error, or
     * ignores the parameter and gets an encrypted session.
     */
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
