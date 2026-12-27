package com.venusta.server.sync

import com.venusta.server.changes.SyncChange
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable data class SyncOperation(
    val operationId: String, val entityType: String, val entityId: String, val action: String,
    val scopeType: String, val scopeId: String, val baseVersion: Long? = null, val payload: JsonElement? = null
)

@Serializable data class SyncPushRequest(val operations: List<SyncOperation>)

@Serializable data class SyncOperationResult(
    val operationId: String, val status: String, val serverVersion: Long? = null, val serverSeq: Long? = null,
    val authoritativePayload: JsonElement? = null, val errorCode: String? = null
)

@Serializable data class SyncPushResponse(val results: List<SyncOperationResult>)

@Serializable data class SyncPullResponse(val changes: List<SyncChange>, val nextCursor: Long, val hasMore: Boolean)

@Serializable data class SyncBootstrapResponse(val records: List<SyncChange>, val cursor: Long, val hasMore: Boolean = false)
