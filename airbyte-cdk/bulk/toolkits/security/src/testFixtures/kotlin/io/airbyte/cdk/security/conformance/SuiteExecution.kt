/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.certs.TestIdentity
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
 * call of the harness: the working directory and the directories that the harness names, the
 * private files of the toolkit, and the output.
 */
internal class SuiteExecution(
    private val harness: TlsConformanceHarness,
    private val fixture: TlsDatabaseFixture,
    private val recording: GeneratedSecret.Recording,
    workingDirectory: Path,
    /** The passphrase of the encrypted client keys of this run. */
    private val passphrase: String,
    /** True when the cases of Airbyte Cloud fail, and are not skipped, without a host for them. */
    private val cloudHostRequired: Boolean,
    /** The fixture under a host that Airbyte Cloud accepts, or null when there is none. */
    cloudHost: (TlsDatabaseFixture) -> TlsDatabaseFixture?,
) {
    val fileFindings = HashMap<String, MutableList<String>>()
    val secretFindings = HashMap<String, MutableList<String>>()
    val observedModes = HashSet<String>()
    var serverChanges = 0
    var harnessCalls = 0

    private val watches: List<DirectoryWatch> =
        listOf(DirectoryWatch(workingDirectory, "the working directory", withoutBuildTool = true)) +
            harness.watchedDirectories.map {
                DirectoryWatch(it, "the directory $it", withoutBuildTool = false)
            }

    /** The fixture under a host that Airbyte Cloud accepts, or null when there is none. */
    private val cloudFixture: TlsDatabaseFixture? = cloudHost(fixture)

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
        val identities: List<TestIdentity> = fixture.clientIdentities
        for (identity in identities) {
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
        val onCloud: TlsDatabaseFixture = onCloud(case) ?: return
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
        val onCloud: TlsDatabaseFixture = onCloud(case) ?: return
        val inputs: TlsInputs = inputs(case.mode).copy(extraParameters = mapOf(parameter))
        val result: OperationResult =
            run(case, TlsConformanceHarness.CHECK, inputs, onCloud, cloud = true)
        val what = "check on Airbyte Cloud with the parameter ${parameter.first}"
        when {
            // The connector refuses the configuration: with the Cloud rule, because the
            // parameter turns encryption off, or with an error of its own, because it does not
            // take the parameter.
            !result.succeeded && result.configErrorMessage != null -> Unit
            // The parameter has no effect: the server must confirm it. A query that fails, or
            // that returns another value, has added its own finding.
            result.succeeded ->
                if (sessionEncrypted(case, inputs, onCloud, cloud = true) == false) {
                    case.failures +=
                        "$what succeeded, and the server reports the session as not encrypted"
                }
            // A failure that is not a configuration error does not show what the parameter did.
            else ->
                case.failures +=
                    "$what: expected a configuration error, or a session that the server " +
                        "reports as encrypted, but it " +
                        describe(result)
        }
    }

    // Case 9.
    fun cdc(case: ConformanceCase, expectSuccess: Boolean) {
        val inputs: TlsInputs = inputs(case.mode).copy(cdc = true)
        val server: String =
            if (expectSuccess) {
                "a server that refuses plain connections"
            } else {
                "a server that presents a certificate of an unknown authority"
            }
        val result: OperationResult = run(case, TlsConformanceHarness.READ, inputs)
        val read = "read with change data capture against $server"
        if (expectSuccess) expectSuccess(case, result, read) else expectFailure(case, result, read)

        // The main connection of a source comes first in a read and decides how the read ends.
        // What the connection of change data capture does shows only when it is opened alone.
        val alone = "the connection of change data capture alone, against $server"
        val config: String = harness.config(case.mode.mode, fixture, inputs)
        val value: String =
            try {
                observed(case, alone, config, inputs) {
                    harness.queryCdc(config, fixture.sessionEncryptedQuery, false)
                }
            } catch (e: CdcConnectionNotIsolated) {
                throw Skip(e.message ?: "the harness cannot open that connection alone")
            } catch (e: Exception) {
                if (expectSuccess) {
                    case.failures += "$alone: expected a connection, but it threw ${describe(e)}"
                }
                return
            }
        when {
            !expectSuccess -> case.failures += "$alone: expected a failure, but it connected"
            encryptedValue(value) != true ->
                case.failures += "$alone: the server does not report the session as encrypted"
        }
    }

    /**
     * The fixture for the cases of Airbyte Cloud. Without one, the case is skipped, or fails with
     * null as the result when the run must have one.
     */
    private fun onCloud(case: ConformanceCase): TlsDatabaseFixture? {
        cloudFixture?.let {
            return it
        }
        if (!cloudHostRequired) throw Skip(NO_CLOUD_HOST)
        case.failures += "$NO_CLOUD_HOST. $CLOUD_HOST_REQUIRED"
        return null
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
        val where: String = if (cloud) "$operation on Airbyte Cloud" else operation
        return observed(case, where, config, inputs, { it.output }) {
            harness.run(operation, config, cloud)
        }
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
                observed(case, "the query for the state of the session", config, inputs) {
                    harness.query(config, fixture.sessionEncryptedQuery, cloud)
                }
            } catch (e: Exception) {
                case.failures += "the query for the state of the session threw ${describe(e)}"
                return null
            }
        val encrypted: Boolean? = encryptedValue(value)
        if (encrypted == null) {
            case.failures +=
                "the query for the state of the session returned neither true nor false"
        }
        return encrypted
    }

    /**
     * Runs one call of the harness. During the call it collects what the JVM writes to its standard
     * output and error; after it, it looks through that text and through [output] of the result for
     * what must not be printed, and at the files, as the end of the process of a connector leaves
     * them.
     *
     * @param where names the call in a finding.
     */
    private fun <T> observed(
        case: ConformanceCase,
        where: String,
        config: String,
        inputs: TlsInputs,
        output: (T) -> String = { "" },
        call: () -> T,
    ): T {
        val mode: String = case.mode.mode
        harnessCalls++
        observedModes += mode
        val streams: StandardStreams.Capture = StandardStreams.capture()
        var written = ""
        try {
            return call().also { written = output(it) }
        } finally {
            val printed: String = written + "\n" + streams.end()
            for (label in printedSecrets(printed, config, inputs)) {
                secretFindings.getOrPut(mode) { mutableListOf() } +=
                    "the output of $where contains $label"
            }
            val found: MutableList<String> = fileFindings.getOrPut(mode) { mutableListOf() }
            // The private files first: they are gone before the directories are looked at, also
            // when the harness names the directory that holds them.
            found += PrivateFilesCheck.closeAndCheck()
            for (watch in watches) {
                found += watch.changes().map { "a file was left in ${watch.name}: $it" }
            }
        }
    }

    /** What [output] must not contain and does contain, as a list of descriptions. */
    private fun printedSecrets(
        output: String,
        config: String,
        inputs: TlsInputs,
    ): List<String> {
        val forbidden: List<Pair<String, String>> =
            harness.secretsIn(config).flatMap { secret ->
                SecretForms.of(secret).map { "a value that secretsIn names" to it }
            } +
                keyLines(inputs.clientKeyPem).map { "a line of the client key" to it } +
                listOfNotNull(inputs.clientKeyPassphrase).flatMap { secret ->
                    SecretForms.of(secret).map { "the passphrase of the client key" to it }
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

    private companion object {
        const val NO_CLOUD_HOST =
            "the fixture is reached on a loopback address, which a connector refuses on Airbyte " +
                "Cloud, and this machine has no other address that reaches the fixture"
        const val CLOUD_HOST_REQUIRED =
            "With the environment variable CI=true the cases of Airbyte Cloud must run: " +
                "this is a failure"
        const val MINIMUM_KEY_LINE = 24
        const val MAXIMUM_OUTPUT = 2000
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
                    else -> "failed with an error that is not a configuration error"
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

        /** What the query for the state of a session returned, or null for another value. */
        fun encryptedValue(value: String): Boolean? =
            when (value.trim().lowercase()) {
                in TRUE_VALUES -> true
                in FALSE_VALUES -> false
                else -> null
            }

        /** The lines of a PEM key that are content: long enough not to show by chance. */
        fun keyLines(pem: String?): List<String> =
            pem.orEmpty()
                .lines()
                .map { it.trim() }
                .filter { it.length >= MINIMUM_KEY_LINE && !it.startsWith("-----") && ':' !in it }
    }
}

/** The host under which a connector on Airbyte Cloud reaches a fixture. */
internal object CloudHosts {
    private const val PROBE_TIMEOUT_MILLIS = 2000

    /**
     * The host of [fixture] when it is not a loopback address; else the first address of this
     * machine that is not a loopback address and that takes a connection on the port of the
     * fixture; else null.
     */
    fun hostFor(fixture: TlsDatabaseFixture): String? {
        if (!CloudHostCheck.isLoopbackOrUnspecified(fixture.host)) return fixture.host
        return LocalAddresses.nonLoopback().firstOrNull { reaches(it, fixture.port) }
    }

    /**
     * A connector on Airbyte Cloud refuses a loopback host, so the cases of the Cloud rule connect
     * to another address of this machine. The certificate of the fixture has a name for each of
     * them. Null when [hostFor] finds no host.
     */
    fun view(fixture: TlsDatabaseFixture): TlsDatabaseFixture? {
        val host: String = hostFor(fixture) ?: return null
        return if (host == fixture.host) fixture else HostView(fixture, host)
    }

    private fun reaches(address: String, port: Int): Boolean =
        try {
            Socket().use { it.connect(InetSocketAddress(address, port), PROBE_TIMEOUT_MILLIS) }
            true
        } catch (_: IOException) {
            false
        }

    private class HostView(
        private val fixture: TlsDatabaseFixture,
        override val host: String,
    ) : TlsDatabaseFixture by fixture
}

/** The forms in which a secret can stand in an output. */
internal object SecretForms {
    private const val MINIMUM_LINE = 16
    private const val FIRST_PRINTABLE = ' '
    private const val LAST_ASCII = 0x7E

    /**
     * [secret] as it is; each of its lines of [MINIMUM_LINE] characters or more, when it has line
     * breaks; and each of these as it stands inside a JSON string, and inside a JSON string that is
     * itself inside a JSON string, with and without `\uXXXX` for the characters outside ASCII.
     */
    fun of(secret: String): List<String> {
        val lines: List<String> =
            secret
                .lines()
                .map { it.trim() }
                .filter { it.length >= MINIMUM_LINE }
                .takeIf { secret.lines().size > 1 }
                .orEmpty()
        return (listOf(secret) + lines)
            .flatMap { plain ->
                listOf(false, true).flatMap { ascii ->
                    val once: String = jsonEscaped(plain, ascii)
                    listOf(plain, once, jsonEscaped(once, ascii))
                }
            }
            .distinct()
    }

    /** [value] as the content of a JSON string, without the quotes around it. */
    fun jsonEscaped(value: String, asciiOnly: Boolean = false): String = buildString {
        for (char in value) {
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char < FIRST_PRINTABLE || (asciiOnly && char.code > LAST_ASCII) ->
                    append("\\u").append("%04X".format(char.code))
                else -> append(char)
            }
        }
    }
}
