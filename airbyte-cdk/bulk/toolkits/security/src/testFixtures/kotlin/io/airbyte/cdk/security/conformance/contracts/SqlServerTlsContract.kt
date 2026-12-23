/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance.contracts

import io.airbyte.cdk.security.conformance.TlsContract
import io.airbyte.cdk.security.conformance.TlsModeContract

/**
 * The encryption modes of SQL Server, as the Microsoft JDBC driver documents its `encrypt` and
 * `trustServerCertificate` properties.
 *
 * - `unencrypted` (`encrypt=false`, `trustServerCertificate=true`) encrypts the login only. When
 *   the server forces encryption, the session is encrypted and the driver verifies nothing. With
 *   `encrypt=false` alone, the driver verifies the certificate of a server that forces encryption
 *   against the trust store of the JVM, and the mode has no setting for a CA certificate.
 * - `encrypted_trust_server_certificate` (`encrypt=true`, `trustServerCertificate=true`) always
 *   uses TLS and verifies nothing.
 * - `encrypted_verify_certificate` (`encrypt=true`, `trustServerCertificate=false`) also verifies
 *   that a trusted authority signed the server certificate and that the certificate is for the host
 *   name of the connection. It takes the CA certificate.
 *
 * No mode takes a client certificate: SQL Server does not authenticate a client with one.
 */
object SqlServerTlsContract : TlsContract {
    const val UNENCRYPTED: String = "unencrypted"
    const val ENCRYPTED_TRUST_SERVER_CERTIFICATE: String = "encrypted_trust_server_certificate"
    const val ENCRYPTED_VERIFY_CERTIFICATE: String = "encrypted_verify_certificate"

    override val database: String = "mssql"

    override val modes: List<TlsModeContract> =
        listOf(
            TlsModeContract(
                mode = UNENCRYPTED,
                encrypts = false,
                verifiesChain = false,
                verifiesHostName = false,
                takesCaCertificate = false,
                takesClientCertificate = false,
                encryptsWhenOffered = false,
                encryptsWhenRequired = true,
            ),
            TlsModeContract(
                mode = ENCRYPTED_TRUST_SERVER_CERTIFICATE,
                encrypts = true,
                verifiesChain = false,
                verifiesHostName = false,
                takesCaCertificate = false,
                takesClientCertificate = false,
            ),
            TlsModeContract(
                mode = ENCRYPTED_VERIFY_CERTIFICATE,
                encrypts = true,
                verifiesChain = true,
                verifiesHostName = true,
                takesCaCertificate = true,
                takesClientCertificate = false,
            ),
        )
}
