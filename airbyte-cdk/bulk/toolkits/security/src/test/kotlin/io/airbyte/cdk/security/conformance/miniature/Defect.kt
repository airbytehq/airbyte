/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.miniature

/**
 * One promise that a connector of the tests can be told to break. The tests of the conformance
 * suite break one at a time and assert which cases fail.
 */
internal enum class Defect {
    /** A verifying mode connects with the settings of a mode that verifies nothing. */
    SKIPS_CHAIN_VERIFICATION,

    /** The mode that verifies the host name connects with the settings of one that does not. */
    SKIPS_HOST_NAME_CHECK,

    /** One operation does not apply the Cloud rule. */
    IGNORES_CLOUD_RULE_ON_ONE_OPERATION,

    /** The Cloud rule looks at the mode and not at the properties after the user parameters. */
    LETS_DOWNGRADE_THROUGH,

    /** The CA certificate is also written to a file in the working directory. */
    LEAVES_FILE_IN_WORKING_DIRECTORY,

    /** A private file is made readable for everyone. */
    WIDENS_FILE_PERMISSIONS,

    /** The password of a key store that the toolkit generated is logged. */
    PRINTS_GENERATED_PASSWORD,

    /** The client key is logged. */
    PRINTS_CLIENT_KEY,

    /** The driver properties are logged with their values. */
    PRINTS_DRIVER_PROPERTIES,

    /** The first mode that always encrypts connects with settings that do not. */
    CLAIMS_ENCRYPTION,

    /** The change data capture path connects with the settings of a mode that verifies nothing. */
    CDC_SKIPS_VERIFICATION,
}
