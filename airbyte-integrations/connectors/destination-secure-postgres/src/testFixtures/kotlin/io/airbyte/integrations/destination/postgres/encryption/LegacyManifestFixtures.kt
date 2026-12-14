/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.annotation.JsonProperty

// Historical test data only: production no longer loads or compiles approved manifests.
enum class FieldAction {
    ENCRYPT,
    CLEARTEXT,
    DISCARD,
}

data class ApprovedField(
    @param:JsonProperty("type") val type: LogicalType,
    @param:JsonProperty("nullable") val nullable: Boolean,
    @param:JsonProperty("action") val action: FieldAction,
)

data class ApprovedStream(
    val namespace: String? = null,
    val stream: String = "",
    val fields: Map<String, ApprovedField> = emptyMap(),
)

data class ApprovedManifest(
    val version: Int = 1,
    val id: String = "",
    val streams: List<ApprovedStream> = emptyList(),
)
