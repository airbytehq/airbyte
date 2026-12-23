/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.contracts

import io.airbyte.cdk.security.conformance.TlsContract
import io.airbyte.cdk.security.conformance.TlsModeContract

/**
 * The encryption modes of PostgreSQL, as the PostgreSQL JDBC driver documents its `sslmode` values.
 *
 * - `disable` never uses TLS, and fails with a server that takes TLS connections only.
 * - `allow` tries a plain connection first and uses TLS when the server refuses that one.
 * - `prefer` tries TLS first and falls back to a plain connection when the server has no TLS.
 * - `require` always uses TLS and verifies nothing. The driver does not read a CA certificate in
 *   this mode.
 * - `verify-ca` also verifies that a trusted authority signed the server certificate.
 * - `verify-full` also verifies that the certificate is for the host name of the connection.
 *
 * The two verifying modes take the CA certificate and, for a server that asks for one, a client
 * certificate with its key.
 */
object PostgresTlsContract : TlsContract {
    const val DISABLE: String = "disable"
    const val ALLOW: String = "allow"
    const val PREFER: String = "prefer"
    const val REQUIRE: String = "require"
    const val VERIFY_CA: String = "verify-ca"
    const val VERIFY_FULL: String = "verify-full"

    override val database: String = "postgres"

    override val modes: List<TlsModeContract> =
        listOf(
            plain(DISABLE, encryptsWhenOffered = false, encryptsWhenRequired = false),
            plain(ALLOW, encryptsWhenOffered = false, encryptsWhenRequired = true),
            plain(PREFER, encryptsWhenOffered = true, encryptsWhenRequired = true),
            TlsModeContract(
                mode = REQUIRE,
                encrypts = true,
                verifiesChain = false,
                verifiesHostName = false,
                takesCaCertificate = false,
                takesClientCertificate = false,
            ),
            TlsModeContract(
                mode = VERIFY_CA,
                encrypts = true,
                verifiesChain = true,
                verifiesHostName = false,
                takesCaCertificate = true,
                takesClientCertificate = true,
            ),
            TlsModeContract(
                mode = VERIFY_FULL,
                encrypts = true,
                verifiesChain = true,
                verifiesHostName = true,
                takesCaCertificate = true,
                takesClientCertificate = true,
            ),
        )

    private fun plain(
        mode: String,
        encryptsWhenOffered: Boolean,
        encryptsWhenRequired: Boolean,
    ): TlsModeContract =
        TlsModeContract(
            mode = mode,
            encrypts = false,
            verifiesChain = false,
            verifiesHostName = false,
            takesCaCertificate = false,
            takesClientCertificate = false,
            encryptsWhenOffered = encryptsWhenOffered,
            encryptsWhenRequired = encryptsWhenRequired,
        )
}
