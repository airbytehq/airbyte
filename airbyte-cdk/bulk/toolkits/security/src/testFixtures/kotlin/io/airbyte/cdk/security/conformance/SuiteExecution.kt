/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.fixtures.LocalAddresses
import io.airbyte.cdk.security.fixtures.ServerCertificate
import io.airbyte.cdk.security.fixtures.ServerTls
import io.airbyte.cdk.security.fixtures.TlsDatabaseFixture
import io.airbyte.cdk.security.host.CloudHostCheck
import io.airbyte.cdk.security.material.GeneratedSecret
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Path

/** What a step needs from the server: a certificate, a TLS mode, client certificates or not. */
internal data class ServerState(
    val certificate: ServerCertificate,
    val tls: ServerTls,
    val clientCertificate: Boolean = false,
) {
    companion object {
        /** The state in which a fixture starts. */
        val OFFERED = ServerState(ServerCertificate.VALID, ServerTls.OFFERED)
        val REQUIRED = ServerState(ServerCertificate.VALID, ServerTls.REQUIRED)
        val WITHOUT_TLS = ServerState(ServerCertificate.VALID, ServerTls.OFF)
        val CLIENT_CERTIFICATE_REQUIRED =
            ServerState(ServerCertificate.VALID, ServerTls.REQUIRED, clientCertificate = true)

        /**
         * One setting changes from each state to the next. The server starts in the first one; the
         * two states that a fixture may not have come last.
         */
        val ORDER: List<ServerState> =
            listOf(
                OFFERED,
                ServerState(ServerCertificate.WRONG_HOST, ServerTls.OFFERED),
                ServerState(ServerCertificate.EXPIRED, ServerTls.OFFERED),
                ServerState(ServerCertificate.OTHER_CA, ServerTls.OFFERED),
                ServerState(ServerCertificate.OTHER_CA, ServerTls.REQUIRED),
                REQUIRED,
                CLIENT_CERTIFICATE_REQUIRED,
                WITHOUT_TLS,
            )
    }
}

/** One part of a case: what [body] does with the server in [state]. */
internal class Step(
    val case: ConformanceCase,
    val state: ServerState,
    val body: SuiteExecution.(ConformanceCase) -> Unit,
)

/**
 * The steps of one run of the suite against one server, and what the suite observes around every
 * call of the harness: the working directory, the private files of the toolkit, and the output.
 */
internal class SuiteExecution(
    private val harness: TlsConformanceHarness,
    private val fixture: TlsDatabaseFixture,
    private val recording: GeneratedSecret.Recording,
    workingDirectory: Path,
    /** The passphrase of the encrypted client keys of this run. */
    private val passphrase: String,
) {
    val fileFindings = HashMap<String, MutableList<String>>()
    val secretFindings = HashMap<String, MutableList<String>>()
    val observedModes = HashSet<String>()
    var serverChanges = 0
    var harnessCalls = 0

    private val watch = WorkingDirectoryWatch(workingDirectory)

    /** The fixture under a host that Airbyte Cloud accepts, or null when there is none. */
    private val cloudFixture: TlsDatabaseFixture? = cloudView(fixture)

    /** Runs [steps] grouped by the state of the server, in the order of [ServerState.ORDER]. */
    fun run(steps: List<Step>) {
        var current: ServerState = ServerState.OFFERED
        val byState: Map<ServerState, List<Step>> = steps.groupBy { it.state }
        val order: List<ServerState> =
            ServerState.ORDER + (byState.keys - ServerState.ORDER.toSet())
        for (state in order) {
            val stepsOfState: List<Step> = byState[state] ?: continue
            val unsupported: String? = apply(state)
            if (unsupported == null && state != current) {
                serverChanges++
                current = state
            }
            for (step in stepsOfState) {
                if (unsupported != null) {
                    step.case.skips += unsupported
                    continue
                }
                step.case.ran = true
                try {
                    step.body(this, step.case)
                } catch (skip: Skip) {
                    step.case.skips += skip.reason
                } catch (e: Exception) {
                    step.case.failures += "the harness threw ${describe(e)}"
                } catch (e: AssertionError) {
                    step.case.failures += "the harness threw ${describe(e)}"
                }
            }
        }
    }

    /**
     * Puts the server into [state]. Returns the reason when the fixture cannot give it. The
     * settings that a fixture may not have come first, so that no other setting changes for a state
     * that is then skipped.
     */
    private fun apply(state: ServerState): String? =
        try {
            if (state.clientCertificate) fixture.requireClientCertificate(true)
            fixture.tls(state.tls)
            fixture.present(state.certificate)
            if (!state.clientCertificate) fixture.requireClientCertificate(false)
            null
        } catch (e: UnsupportedOperationException) {
            e.message ?: "the fixture cannot give this server setting"
        }

    // Case 1.
    fun connects(case: ConformanceCase) {
        val inputs: TlsInputs = inputs(case.mode)
        val result: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs)
        if (!expectSuccess(case, result, "check against a server that offers TLS")) return
        val encrypted: Boolean = sessionEncrypted(case, inputs) ?: return
        if (encrypted != case.mode.encryptsWhenOffered) {
            case.failures +=
                "the server reports the session as ${encryptedText(encrypted)}; " +
                    "the contract says ${encryptedText(case.mode.encryptsWhenOffered)} " +
                    "with a server that offers TLS"
        }
    }

    // Case 2, for a mode that always encrypts.
    fun refusesServerWithoutTls(case: ConformanceCase) {
        val result: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs(case.mode))
        expectFailure(case, result, "check against a server without TLS")
    }

    // Case 2, for the other modes.
    fun meetsServerThatRequiresTls(case: ConformanceCase) {
        val inputs: TlsInputs = inputs(case.mode)
        val result: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs)
        val what = "check against a server that refuses plain connections"
        if (!case.mode.encryptsWhenRequired) {
            expectFailure(case, result, what)
            return
        }
        if (!expectSuccess(case, result, what)) return
        if (sessionEncrypted(case, inputs) == false) {
            case.failures +=
                "the server refuses plain connections, but reports the session as not encrypted"
        }
    }

    // Case 3.
    fun verifies(case: ConformanceCase, refuses: Boolean, certificate: String) {
        val result: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs(case.mode))
        val what = "check against a server that presents $certificate"
        if (refuses) expectFailure(case, result, what) else expectSuccess(case, result, what)
    }

    // Case 4.
    fun clientCertificate(case: ConformanceCase) {
        val identity = fixture.clientIdentity
        for (format in KeyFormat.entries.filter { it.supports(identity.algorithm) }) {
            val keyPassphrase: String? = passphrase.takeIf { format.encrypted }
            val inputs: TlsInputs =
                inputs(case.mode)
                    .copy(
                        clientCertificatePem = identity.chainPem,
                        clientKeyPem = identity.keyPem(format, keyPassphrase),
                        clientKeyPassphrase = keyPassphrase,
                    )
            val result: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs)
            expectSuccess(
                case,
                result,
                "check with a client certificate and a ${identity.algorithm} key in the " +
                    "form $format, against a server that requires a client certificate",
            )
        }
        val without: OperationResult = run(case, TlsConformanceHarness.CHECK, inputs(case.mode))
        expectFailure(
            case,
            without,
            "check without a client certificate, against a server that requires one",
        )
    }

    // Case 5.
    fun cloudRule(case: ConformanceCase, operation: String) {
        val inputs: TlsInputs = inputs(case.mode)
        val selfManaged: OperationResult = run(case, operation, inputs)
        if (endsWithCloudRule(selfManaged)) {
            case.failures +=
                "$operation outside Airbyte Cloud ended with the message of the Cloud rule"
        }
        val onCloud: TlsDatabaseFixture = cloudFixture ?: throw Skip(NO_CLOUD_HOST)
        val cloud: OperationResult = run(case, operation, inputs, onCloud, cloud = true)
        if (case.mode.encrypts) {
            expectSuccess(case, cloud, "$operation on Airbyte Cloud")
            return
        }
        if (!endsWithCloudRule(cloud)) {
            case.failures +=
                "$operation on Airbyte Cloud, without an SSH tunnel: expected a " +
                    "configuration error that starts with the message of the Cloud rule, " +
                    "but it " +
                    describe(cloud)
        }
        val tunnelled: OperationResult =
            run(case, operation, inputs.copy(sshTunnel = true), onCloud, cloud = true)
        if (endsWithCloudRule(tunnelled)) {
            case.failures +=
                "$operation on Airbyte Cloud, with an SSH tunnel, ended with the message of " +
                    "the Cloud rule"
        }
    }

    // Case 6.
    fun cloudDowngrade(case: ConformanceCase) {
        val parameter: Pair<String, String> = harness.downgradeParameter ?: return
        val onCloud: TlsDatabaseFixture = cloudFixture ?: throw Skip(NO_CLOUD_HOST)
        val inputs: TlsInputs = inputs(case.mode).copy(extraParameters = mapOf(parameter))
        val result: OperationResult =
            run(case, TlsConformanceHarness.CHECK, inputs, onCloud, cloud = true)
        val what = "check on Airbyte Cloud with the parameter ${parameter.first}"
        when {
            result.succeeded ->
                if (sessionEncrypted(case, inputs, onCloud, cloud = true) == false) {
                    case.failures +=
                        "$what succeeded, and the server reports the session as not encrypted"
                }
            result.configErrorMessage == null ->
                case.failures +=
                    "$what: expected a configuration error or an encrypted session, but it " +
                        describe(result)
        }
    }

    // Case 9.
    fun cdc(case: ConformanceCase, expectSuccess: Boolean) {
        val result: OperationResult =
            run(case, TlsConformanceHarness.READ, inputs(case.mode).copy(cdc = true))
        if (expectSuccess) {
            expectSuccess(
                case,
                result,
                "read with change data capture against a server that refuses plain connections",
            )
        } else {
            expectFailure(
                case,
                result,
                "read with change data capture against a server that presents a certificate " +
                    "of an unknown authority",
            )
        }
    }

    /** The inputs that [mode] takes without a client certificate. */
    private fun inputs(mode: TlsModeContract): TlsInputs =
        TlsInputs(caCertificatePem = fixture.trustedCaPem.takeIf { mode.takesCaCertificate })

    private fun run(
        case: ConformanceCase,
        operation: String,
        inputs: TlsInputs,
        on: TlsDatabaseFixture = fixture,
        cloud: Boolean = false,
    ): OperationResult {
        val config: String = harness.config(case.mode.mode, on, inputs)
        val result: OperationResult =
            observed(case.mode.mode) { harness.run(operation, config, cloud) }
        val where: String = if (cloud) "$operation on Airbyte Cloud" else operation
        for (label in printedSecrets(result.output, config, inputs)) {
            secretFindings.getOrPut(case.mode.mode) { mutableListOf() } +=
                "the output of $where contains $label"
        }
        return result
    }

    /** Null, with a failure of the case, when the query cannot run or returns another value. */
    private fun sessionEncrypted(
        case: ConformanceCase,
        inputs: TlsInputs,
        on: TlsDatabaseFixture = fixture,
        cloud: Boolean = false,
    ): Boolean? {
        val config: String = harness.config(case.mode.mode, on, inputs)
        val value: String =
            try {
                observed(case.mode.mode) {
                    harness.query(config, fixture.sessionEncryptedQuery, cloud)
                }
            } catch (e: Exception) {
                case.failures += "the query for the state of the session threw ${describe(e)}"
                return null
            }
        return when (value.trim().lowercase()) {
            in TRUE_VALUES -> true
            in FALSE_VALUES -> false
            else -> {
                case.failures +=
                    "the query for the state of the session returned neither true nor false"
                null
            }
        }
    }

    /**
     * Runs one call of the harness and then looks at the files, as the end of the process of a
     * connector leaves them.
     */
    private fun <T> observed(mode: String, call: () -> T): T {
        harnessCalls++
        observedModes += mode
        try {
            return call()
        } finally {
            val found: MutableList<String> = fileFindings.getOrPut(mode) { mutableListOf() }
            found += watch.changes().map { "a file was left in the working directory: $it" }
            found += PrivateFilesCheck.closeAndCheck()
        }
    }

    /** What [output] must not contain and does contain, as a list of descriptions. */
    private fun printedSecrets(
        output: String,
        config: String,
        inputs: TlsInputs,
    ): List<String> {
        val forbidden: List<Pair<String, String>> =
            harness.secretsIn(config).map { "a value that secretsIn names" to it } +
                keyLines(inputs.clientKeyPem).map { "a line of the client key" to it } +
                listOfNotNull(inputs.clientKeyPassphrase).map {
                    "the passphrase of the client key" to it
                } +
                recording.values().map { "a password that the toolkit generated" to it }
        return forbidden
            .filter { (_, value) -> value.isNotBlank() && output.contains(value) }
            .map { it.first }
            .distinct()
    }

    private fun expectSuccess(
        case: ConformanceCase,
        result: OperationResult,
        what: String,
    ): Boolean {
        if (!result.succeeded) {
            case.failures += "$what: expected success, but it ${describe(result)}"
        }
        return result.succeeded
    }

    private fun expectFailure(case: ConformanceCase, result: OperationResult, what: String) {
        if (result.succeeded) case.failures += "$what: expected a failure, but it succeeded"
    }

    private class Skip(val reason: String) : RuntimeException(reason)

    private class HostView(
        private val fixture: TlsDatabaseFixture,
        override val host: String,
    ) : TlsDatabaseFixture by fixture

    private companion object {
        const val NO_CLOUD_HOST =
            "the fixture is reached on a loopback address, which a connector refuses on Airbyte " +
                "Cloud, and this machine has no other address that reaches the fixture"
        const val MINIMUM_KEY_LINE = 24
        const val MAXIMUM_OUTPUT = 2000
        const val PROBE_TIMEOUT_MILLIS = 2000
        val TRUE_VALUES = setOf("true", "t", "1")
        val FALSE_VALUES = setOf("false", "f", "0")

        fun endsWithCloudRule(result: OperationResult): Boolean {
            val message: String = result.configErrorMessage ?: return false
            return message.startsWith(CloudConnectionPolicy.MESSAGE) ||
                message.startsWith(CloudConnectionPolicy.MESSAGE_NO_TUNNEL)
        }

        fun describe(result: OperationResult): String {
            val ending: String =
                when {
                    result.succeeded -> "succeeded"
                    result.configErrorMessage != null ->
                        "failed with the configuration error \"${result.configErrorMessage}\""
                    else -> "failed without a configuration error"
                }
            if (result.succeeded || result.output.isBlank()) return ending
            return "$ending\n    End of its output:\n" +
                result.output.takeLast(MAXIMUM_OUTPUT).trim().prependIndent("    ")
        }

        fun describe(e: Throwable): String =
            generateSequence(e) { it.cause }
                .take(3)
                .joinToString(", caused by ") { "${it.javaClass.name}: ${it.message}" }

        fun encryptedText(encrypted: Boolean): String =
            if (encrypted) "encrypted" else "not encrypted"

        /** The lines of a PEM key that are content: long enough not to show by chance. */
        fun keyLines(pem: String?): List<String> =
            pem.orEmpty()
                .lines()
                .map { it.trim() }
                .filter { it.length >= MINIMUM_KEY_LINE && !it.startsWith("-----") && ':' !in it }

        /**
         * A connector on Airbyte Cloud refuses a loopback host, so the cases of the Cloud rule
         * connect to another address of this machine. The certificate of the fixture has a name for
         * each of them.
         */
        fun cloudView(fixture: TlsDatabaseFixture): TlsDatabaseFixture? {
            if (!CloudHostCheck.isLoopbackOrUnspecified(fixture.host)) return fixture
            val address: String =
                LocalAddresses.nonLoopback().firstOrNull { reaches(it, fixture.port) }
                    ?: return null
            return HostView(fixture, address)
        }

        fun reaches(address: String, port: Int): Boolean =
            try {
                Socket().use { it.connect(InetSocketAddress(address, port), PROBE_TIMEOUT_MILLIS) }
                true
            } catch (_: IOException) {
                false
            }
    }
}
