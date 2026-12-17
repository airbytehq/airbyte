/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.nio.file.Path

/**
 * A key store written by the toolkit: where it is, its type, and the password that opens it.
 *
 * A connector builds the properties of its driver from these three values. The file is owner-only
 * and belongs to a [PrivateMaterialFiles], which removes it; do not copy, move or delete it.
 */
class KeyStoreFile
internal constructor(
    /** The absolute path of the file. */
    val path: Path,
    /** The key store type, as `java.security.KeyStore.getInstance` takes it: `PKCS12`. */
    val type: String,
    /** The generated password of the store and of the entries in it. */
    val password: GeneratedSecret,
) {
    override fun toString(): String = "KeyStoreFile(type=$type)"
}
