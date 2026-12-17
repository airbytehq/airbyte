/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.conformance.miniature.Defect

/**
 * The cases that must fail, and no others, when the miniature connector has one [Defect]. The tests
 * of the suite compare this set with what the suite reports.
 */
internal class ExpectedFailures(
    private val contract: TlsContract,
    private val harness: TlsConformanceHarness,
    /** False for a server that cannot run without TLS: the case that needs it is skipped. */
    private val serverWithoutTls: Boolean,
    /** False for a server that has no client certificates. */
    private val clientCertificates: Boolean,
    /** The modes for which an operation makes the toolkit generate a key store password. */
    private val modesWithGeneratedPassword: Set<String>,
    /** The operation of [Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION]. */
    private val defectOperation: String,
) {
    fun of(defect: Defect): Set<String> =
        when (defect) {
            Defect.SKIPS_CHAIN_VERIFICATION ->
                cases(ConformanceCases.VERIFY_CHAIN) { it.verifiesChain } +
                    cases(ConformanceCases.VERIFY_EXPIRED) { it.verifiesChain } +
                    cases(ConformanceCases.VERIFY_HOST) { it.verifiesChain && it.verifiesHostName }
            Defect.SKIPS_HOST_NAME_CHECK ->
                cases(ConformanceCases.VERIFY_HOST) { it.verifiesHostName }
            Defect.IGNORES_CLOUD_RULE_ON_ONE_OPERATION ->
                cases(ConformanceCases.cloudRule(defectOperation)) { !it.encrypts } +
                    // The case of the user parameter runs check: without the Cloud rule on that
                    // operation, the parameter goes through.
                    cases(ConformanceCases.CLOUD_DOWNGRADE) {
                        it.encrypts && defectOperation == TlsConformanceHarness.CHECK
                    }
            Defect.LETS_DOWNGRADE_THROUGH -> cases(ConformanceCases.CLOUD_DOWNGRADE) { it.encrypts }
            Defect.LEAVES_FILE_IN_WORKING_DIRECTORY,
            Defect.WIDENS_FILE_PERMISSIONS ->
                cases(ConformanceCases.FILES) { it.takesCaCertificate }
            Defect.PRINTS_GENERATED_PASSWORD ->
                cases(ConformanceCases.SECRETS) { it.mode in modesWithGeneratedPassword }
            Defect.PRINTS_CLIENT_KEY ->
                cases(ConformanceCases.SECRETS) { it.takesClientCertificate && clientCertificates }
            Defect.PRINTS_DRIVER_PROPERTIES -> cases(ConformanceCases.SECRETS) { true }
            Defect.CLAIMS_ENCRYPTION -> {
                val first: String = contract.modes.first { it.encrypts }.mode
                setOfNotNull(
                    ConformanceCases.id(first, ConformanceCases.CONNECTS),
                    ConformanceCases.id(first, ConformanceCases.TLS_REQUIRED).takeIf {
                        serverWithoutTls
                    },
                    ConformanceCases.id(first, ConformanceCases.CLOUD_DOWNGRADE),
                )
            }
            Defect.CDC_SKIPS_VERIFICATION ->
                if (harness.hasCdc) cases(ConformanceCases.CDC) { it.verifiesChain } else emptySet()
        }

    private fun cases(name: String, of: (TlsModeContract) -> Boolean): Set<String> =
        contract.modes.filter(of).map { ConformanceCases.id(it.mode, name) }.toSet()
}

/** The ids of the cases of [report] that ended with [outcome]. */
internal fun SuiteReport.casesWith(outcome: CaseOutcome): Set<String> =
    result.outcomes.filterValues { it == outcome }.keys
