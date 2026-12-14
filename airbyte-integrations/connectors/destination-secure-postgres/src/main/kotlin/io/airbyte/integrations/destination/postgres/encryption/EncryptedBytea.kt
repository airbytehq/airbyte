/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import io.airbyte.cdk.load.data.StringValue
import java.util.HexFormat

/** Transport representation only; a hex prefix is not proof of encryption/authentication. */
object EncryptedBytea {
    fun toCsvValue(envelope: ByteArray): StringValue {
        require(
            envelope.isNotEmpty() && envelope.size <= StoredEncryptedFieldCodec.MAX_ENVELOPE_BYTES,
        ) {
            "Invalid encrypted BYTEA size"
        }
        return StringValue("\\x" + HexFormat.of().formatHex(envelope))
    }
}
