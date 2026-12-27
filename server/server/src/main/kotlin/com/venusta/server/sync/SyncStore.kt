package com.venusta.server.sync

import com.venusta.server.auth.AuthUser
import com.venusta.server.changes.RecordKey
import com.venusta.server.changes.appendChange
import com.venusta.server.changes.jsonOrNull
import com.venusta.server.changes.toChange
import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.database.first
import com.venusta.server.database.list
import com.venusta.server.groups.createGroup
import com.venusta.server.groups.groupExists
import com.venusta.server.groups.isActiveMember
import com.venusta.server.groups.isGroupAdmin
import com.venusta.server.http.asUuid
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID
import kotlinx.serialization.json.JsonElement

/** The records of every user and group: takes changes from phones and hands them to the others (ADR 0003). */
internal class SyncStore(private val database: Database) {
    /** A client batch is one transaction so cascades cannot be only half applied. The results keep the client's order. */
    fun apply(user: AuthUser, operations: List<SyncOperation>): List<SyncOperationResult> = try {
        database.transaction { connection ->
            val applied = orderedSyncOperations(operations).map { it to applyOrRefuse(connection, user, it) }
            val results = operations.map { sent -> applied.first { it.first === sent }.second }
            if (results.any { it.status != ACCEPTED && it.status != DUPLICATE }) throw BatchRejected(results)
            results
        }
    } catch (rejected: BatchRejected) {
        rejected.results.map {
            if (it.status == ACCEPTED) SyncOperationResult(it.operationId, REJECTED, authoritativePayload = it.authoritativePayload, errorCode = "BATCH_ROLLED_BACK") else it
        }
    }

    /** Invalid data is refused for that change only, so the client can hold it aside and sync the rest. */
    private fun applyOrRefuse(connection: Connection, user: AuthUser, operation: SyncOperation): SyncOperationResult = try {
        connection.applyOperation(user, operation)
    } catch (invalid: IllegalArgumentException) {
        SyncOperationResult(operation.operationId, REJECTED, errorCode = "INVALID_CHANGE")
    }

    /** Every change after a cursor, in the order they were made. */
    fun pull(userId: UUID, after: Long, limit: Int): SyncPullResponse = database.query { connection ->
        val changes = connection.list(
            """
            SELECT c.server_seq,c.operation_id,c.scope_type,c.scope_id,c.entity_type,c.entity_id,c.action,c.server_version,c.payload
            FROM change_log c WHERE c.server_seq>? AND (
              (c.scope_type='PERSONAL' AND c.scope_id=?) OR
              (c.scope_type='GROUP' AND EXISTS(SELECT 1 FROM group_members gm WHERE gm.group_id=c.scope_id AND gm.user_id=? AND gm.left_at IS NULL))
            ) ORDER BY c.server_seq LIMIT ?
            """.trimIndent(),
            after, userId, userId, limit + 1, read = ResultSet::toChange
        )
        val (page, hasMore) = pageOf(changes, limit)
        SyncPullResponse(page, page.lastOrNull()?.serverSeq ?: after, hasMore)
    }

    /** The newest version of every record, for a phone that starts empty. */
    fun bootstrap(userId: UUID, after: Long, limit: Int): SyncBootstrapResponse = database.query { connection ->
        val records = connection.list(
            """
            SELECT server_seq,NULL::uuid AS operation_id,scope_type,scope_id,entity_type,entity_id,
                   CASE WHEN deleted_at IS NULL THEN 'UPSERT' ELSE 'DELETE' END AS action,version,payload
            FROM sync_entities e WHERE server_seq>? AND (
              (scope_type='PERSONAL' AND scope_id=?) OR
              (scope_type='GROUP' AND EXISTS(SELECT 1 FROM group_members gm WHERE gm.group_id=e.scope_id AND gm.user_id=? AND gm.left_at IS NULL))
            ) ORDER BY server_seq LIMIT ?
            """.trimIndent(),
            after, userId, userId, limit + 1, read = ResultSet::toChange
        )
        val members = connection.list(
            """
            SELECT gm.server_seq,NULL::uuid,'GROUP',gm.group_id,'GROUP_MEMBER',gm.user_id,'UPSERT',1,
                   jsonb_build_object('userId',gm.user_id::text,'username',u.username::text,'displayName',u.display_name)
            FROM group_members gm JOIN users u ON u.id=gm.user_id
            WHERE gm.server_seq>? AND gm.left_at IS NULL AND EXISTS(SELECT 1 FROM group_members mine WHERE mine.group_id=gm.group_id AND mine.user_id=? AND mine.left_at IS NULL)
            ORDER BY gm.server_seq LIMIT ?
            """.trimIndent(),
            after, userId, limit + 1, read = ResultSet::toChange
        )
        val (page, hasMore) = pageOf((records + members).sortedBy { it.serverSeq }, limit)
        // Advance only to a record actually returned. A concurrent write can then be picked up by normal pull without a skipped sequence.
        SyncBootstrapResponse(page, page.lastOrNull()?.serverSeq ?: after, hasMore)
    }
}

private const val ACCEPTED = "ACCEPTED"
private const val DUPLICATE = "DUPLICATE"
private const val REJECTED = "REJECTED"
private const val CONFLICT = "CONFLICT"

private class BatchRejected(val results: List<SyncOperationResult>) : RuntimeException("Sync batch was rolled back")

private class StoredRecord(val version: Long, val serverSeq: Long, val payload: JsonElement?)

private fun Connection.applyOperation(user: AuthUser, operation: SyncOperation): SyncOperationResult {
    fun rejected(code: String) = SyncOperationResult(operation.operationId, REJECTED, errorCode = code)

    val operationId = operation.operationId.asUuid("operationId")
    val entityId = operation.entityId.asUuid("entityId")
    val type = requireNotNull(RecordType.of(operation.entityType)) { "Unsupported entity type" }
    val action = operation.action.uppercase()
    require(action == "UPSERT" || action == "DELETE") { "Unsupported action" }
    findResult(operationId, user.userId)?.let { return it }

    val scopeType = operation.scopeType.uppercase()
    // ADR 0011: a group guest keeps its personal records on its own server.
    if (user.guest && scopeType != "GROUP") return rejected("GROUP_GUEST")
    require(scopeType == if (type.shared) "GROUP" else "PERSONAL") { "Entity type is not valid for this scope" }
    val scopeId = if (type.shared) operation.scopeId.asUuid("scopeId") else user.userId.also {
        require(operation.scopeId == "SELF" || operation.scopeId.equals(it.toString(), true)) { "Personal scope must belong to the authenticated user" }
    }
    require(type != RecordType.GROUP || entityId == scopeId) { "Group entity ID must match group scope ID" }
    val payload = if (action == "DELETE") null else requireNotNull(operation.payload) { "UPSERT requires payload" }.also { validatePayload(type, entityId, it) }

    if (type.shared) groupRefusal(user, scopeId, type, action)?.let { return rejected(it) }

    val record = RecordKey(scopeType, scopeId, type.name, entityId)
    val current = findRecord(record)
    if (current != null && operation.baseVersion != null && operation.baseVersion != current.version) {
        return SyncOperationResult(operation.operationId, CONFLICT, current.version, current.serverSeq, current.payload, "STALE_VERSION")
    }
    if (current == null && operation.baseVersion != null && operation.baseVersion > 0) {
        return SyncOperationResult(operation.operationId, CONFLICT, errorCode = "ENTITY_MISSING")
    }
    if (payload != null) validateReferences(type, payload, scopeId)

    val version = (current?.version ?: 0) + 1
    val seq = appendChange(record, action, version, payload, user, operationId, operation.baseVersion)
    saveRecord(record, user.userId, version, seq, payload)
    if (type == RecordType.GROUP && action == "DELETE") execute("UPDATE finance_groups SET deleted_at=now() WHERE id=?", scopeId)
    return SyncOperationResult(operation.operationId, ACCEPTED, version, seq, payload)
}

/** Why [user] may not change this group, or null. The first upload of a group creates it. */
private fun Connection.groupRefusal(user: AuthUser, groupId: UUID, type: RecordType, action: String): String? {
    var created = false
    if (type == RecordType.GROUP && action == "UPSERT") {
        // ADR 0011: a group guest only joins groups this server already hosts.
        if (user.guest && !groupExists(groupId)) return "GROUP_GUEST"
        created = createGroup(groupId, user.userId)
    }
    return when {
        !isActiveMember(user.userId, groupId) -> "NOT_GROUP_MEMBER"
        type == RecordType.GROUP && !created && !isGroupAdmin(user.userId, groupId) -> "NOT_GROUP_ADMIN"
        else -> null
    }
}

/** The result of a change that this user already sent; the answer was lost on the way. */
private fun Connection.findResult(operationId: UUID, userId: UUID): SyncOperationResult? =
    first("SELECT server_version,server_seq,payload FROM change_log WHERE operation_id=? AND actor_user_id=?", operationId, userId) {
        SyncOperationResult(operationId.toString(), DUPLICATE, it.getLong(1), it.getLong(2), it.jsonOrNull(3))
    }

private fun Connection.findRecord(record: RecordKey): StoredRecord? = first(
    "SELECT version,server_seq,payload FROM sync_entities WHERE entity_type=? AND entity_id=? AND scope_type=? AND scope_id=? FOR UPDATE",
    record.entityType, record.entityId, record.scopeType, record.scopeId
) { StoredRecord(it.getLong(1), it.getLong(2), it.jsonOrNull(3)) }

private fun Connection.saveRecord(record: RecordKey, ownerId: UUID, version: Long, serverSeq: Long, payload: JsonElement?) = execute(
    """
    INSERT INTO sync_entities(entity_type,entity_id,scope_type,scope_id,owner_user_id,version,server_seq,payload,deleted_at)
    VALUES (?,?,?,?,?,?,?,?::jsonb,CASE WHEN ? THEN now() ELSE NULL END)
    ON CONFLICT(entity_type,entity_id,scope_type,scope_id) DO UPDATE SET
      owner_user_id=excluded.owner_user_id, version=excluded.version, server_seq=excluded.server_seq, payload=excluded.payload,
      deleted_at=excluded.deleted_at, updated_at=now()
    """.trimIndent(),
    record.entityType, record.entityId, record.scopeType, record.scopeId, ownerId, version, serverSeq, payload?.toString(), payload == null
)
