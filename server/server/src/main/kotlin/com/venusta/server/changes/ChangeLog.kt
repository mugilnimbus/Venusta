package com.venusta.server.changes

import com.venusta.server.auth.AuthUser
import com.venusta.server.database.first
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** One row of the change log, as phones receive it. */
@Serializable data class SyncChange(
    val serverSeq: Long, val operationId: String? = null, val scopeType: String, val scopeId: String,
    val entityType: String, val entityId: String, val action: String, val serverVersion: Long, val payload: JsonElement? = null
)

/** Reads the columns sequence, operation, scope type and ID, record type and ID, action, version, content. */
internal fun ResultSet.toChange() = SyncChange(
    serverSeq = getLong(1), operationId = getObject(2)?.toString(), scopeType = getString(3), scopeId = getObject(4).toString(),
    entityType = getString(5), entityId = getObject(6).toString(), action = getString(7), serverVersion = getLong(8), payload = jsonOrNull(9)
)

internal fun ResultSet.jsonOrNull(column: Int): JsonElement? = getString(column)?.let(Json::parseToJsonElement)

/** Which record a change is about, and who may see it: one user (PERSONAL) or the members of a group (GROUP). */
internal data class RecordKey(val scopeType: String, val scopeId: UUID, val entityType: String, val entityId: UUID)

/**
 * Writes one change and returns its sequence number. [author] is null for a change that the server makes itself.
 *
 * Writers take one transaction-scoped lock before they draw a sequence number. Rows then commit in sequence order,
 * so a client cursor never passes a row that commits later.
 */
internal fun Connection.appendChange(
    record: RecordKey, action: String, version: Long, payload: JsonElement?,
    author: AuthUser? = null, operationId: UUID = UUID.randomUUID(), baseVersion: Long? = null
): Long {
    first("SELECT pg_advisory_xact_lock(?)", CHANGE_LOG_LOCK) { }
    return first(
        """
        INSERT INTO change_log(operation_id,actor_user_id,device_session_id,scope_type,scope_id,entity_type,entity_id,action,base_version,server_version,payload)
        VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb) RETURNING server_seq
        """.trimIndent(),
        operationId, author?.userId, author?.sessionId, record.scopeType, record.scopeId, record.entityType, record.entityId,
        action, baseVersion, version, payload?.toString()
    ) { it.getLong(1) }!!
}

private const val CHANGE_LOG_LOCK = 0x4E494D4255534C4FL
