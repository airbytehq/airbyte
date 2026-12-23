/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk

/**
 * A [ConnectorErrorException] is an exception which readily maps to an
 * [io.airbyte.cdk.output.ConnectorError] object.
 */
sealed class ConnectorErrorException(
    displayMessage: String?,
    exception: Throwable?,
) : RuntimeException(displayMessage, exception)

/**
 * See [io.airbyte.cdk.output.ConfigError].
 *
 * Open so that the CDK can tell its own errors apart by type, see
 * [io.airbyte.cdk.ssh.SshTunnelError]. A connector throws this type itself.
 */
open class ConfigErrorException(
    displayMessage: String,
    exception: Throwable? = null,
) : ConnectorErrorException(displayMessage, exception)

/**
 * See [io.airbyte.cdk.output.TransientError].
 *
 * Open so that the CDK can tell its own errors apart by type, see
 * [io.airbyte.cdk.ssh.SshTunnelError]. A connector throws this type itself.
 */
open class TransientErrorException(
    displayMessage: String,
    exception: Throwable? = null,
) : ConnectorErrorException(displayMessage, exception)

/** See [io.airbyte.cdk.output.SystemError]. */
class SystemErrorException(
    displayMessage: String?,
    exception: Throwable? = null,
) : ConnectorErrorException(displayMessage, exception)
