package com.venusta.server.groups

import com.venusta.server.changes.RecordKey
import com.venusta.server.changes.appendChange
import com.venusta.server.changes.jsonOrNull
import com.venusta.server.database.execute
import com.venusta.server.database.first
import com.venusta.server.database.list
import com.venusta.server.database.uuid
import java.sql.Connection
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Takes a user who deletes the account out of every group. A group with other members stays, without the user's name. */
internal fun Connection.removeFromGroups(userId: UUID, displayName: String) {
    list("SELECT DISTINCT group_id FROM group_members WHERE user_id=? UNION SELECT id FROM finance_groups WHERE created_by_user_id=?", userId, userId) { it.uuid(1) }
        .forEach { groupId ->
            val successor = nextAdmin(groupId, userId)
            if (successor == null) deleteGroup(groupId) else handOver(groupId, userId, displayName, successor)
        }
}

private fun Connection.nextAdmin(groupId: UUID, leaving: UUID): UUID? = first(
    """
    SELECT gm.user_id FROM group_members gm JOIN users u ON u.id=gm.user_id
    WHERE gm.group_id=? AND gm.user_id<>? AND gm.left_at IS NULL AND u.status IN ('ACTIVE','DISABLED')
    ORDER BY CASE gm.role WHEN 'ADMIN' THEN 0 ELSE 1 END, gm.joined_at LIMIT 1
    """.trimIndent(),
    groupId, leaving
) { it.uuid(1) }

private fun Connection.deleteGroup(groupId: UUID) {
    execute("DELETE FROM change_log WHERE scope_type='GROUP' AND scope_id=?", groupId)
    execute("DELETE FROM sync_entities WHERE scope_type='GROUP' AND scope_id=?", groupId)
    execute("DELETE FROM finance_groups WHERE id=?", groupId)
}

private fun Connection.handOver(groupId: UUID, leaving: UUID, displayName: String, successor: UUID) {
    anonymizeRecords(groupId, leaving, displayName)
    anonymizeHistory(groupId, leaving, displayName)
    execute("UPDATE group_members SET role='ADMIN' WHERE group_id=? AND user_id=?", groupId, successor)
    execute("UPDATE finance_groups SET created_by_user_id=? WHERE id=? AND created_by_user_id=?", successor, groupId, leaving)
    execute("UPDATE sync_entities SET owner_user_id=? WHERE scope_type='GROUP' AND scope_id=? AND owner_user_id=?", successor, groupId, leaving)
    execute("DELETE FROM group_members WHERE group_id=? AND user_id=?", groupId, leaving)
    val member = buildJsonObject {
        put("userId", leaving.toString())
        put("username", "deleted-${leaving.toString().take(6)}")
        put("displayName", deletedMemberLabel(leaving))
    }
    appendChange(RecordKey("GROUP", groupId, "GROUP_MEMBER", leaving), "DELETE", 1, member)
}

private class GroupRecord(val entityType: String, val entityId: UUID, val version: Long, val payload: JsonElement)

/** The current records: phones receive each renamed one as a new version. */
private fun Connection.anonymizeRecords(groupId: UUID, userId: UUID, displayName: String) {
    list("SELECT entity_type,entity_id,version,payload FROM sync_entities WHERE scope_type='GROUP' AND scope_id=? AND deleted_at IS NULL AND payload IS NOT NULL FOR UPDATE", groupId) {
        GroupRecord(it.getString(1), it.uuid(2), it.getLong(3), it.jsonOrNull(4)!!)
    }.forEach { record ->
        val next = anonymizeSharedPayload(record.entityType, record.payload, userId, displayName)
        if (next == record.payload) return@forEach
        val version = record.version + 1
        val seq = appendChange(RecordKey("GROUP", groupId, record.entityType, record.entityId), "UPSERT", version, next)
        execute(
            "UPDATE sync_entities SET version=?,server_seq=?,payload=?::jsonb,updated_at=now() WHERE entity_type=? AND entity_id=? AND scope_type='GROUP' AND scope_id=?",
            version, seq, next.toString(), record.entityType, record.entityId, groupId
        )
    }
}

private fun Connection.anonymizeHistory(groupId: UUID, userId: UUID, displayName: String) {
    list("SELECT server_seq,entity_type,payload FROM change_log WHERE scope_type='GROUP' AND scope_id=? AND payload IS NOT NULL FOR UPDATE", groupId) {
        Triple(it.getLong(1), it.getString(2), it.jsonOrNull(3)!!)
    }.forEach { (serverSeq, entityType, payload) ->
        val next = anonymizeSharedPayload(entityType, payload, userId, displayName)
        if (next != payload) execute("UPDATE change_log SET payload=?::jsonb WHERE server_seq=?", next.toString(), serverSeq)
    }
}

/** [payload] without the name of the deleted user. Amounts and shares stay. */
internal fun anonymizeSharedPayload(entityType: String, payload: JsonElement, userId: UUID, displayName: String): JsonElement {
    val source = payload as? JsonObject ?: return payload
    val next = source.toMutableMap()
    val deletedLabel = deletedMemberLabel(userId)
    when (entityType) {
        "GROUP" -> {
            source["members"]?.let { members -> next["members"] = JsonArray(members.jsonArray.filterNot { it.jsonPrimitive.content == displayName }) }
            source["memberAccounts"]?.let { accounts -> next["memberAccounts"] = JsonArray(accounts.jsonArray.filterNot {
                (it as? JsonObject)?.get("userId")?.jsonPrimitive?.content == userId.toString()
            }) }
        }
        "GROUP_EXPENSE" -> {
            if (source["paidBy"]?.jsonPrimitive?.content == displayName) next["paidBy"] = JsonPrimitive(deletedLabel)
            source["participants"]?.let { participants -> next["participants"] = JsonArray(participants.jsonArray.map {
                if (it.jsonPrimitive.content == displayName) JsonPrimitive(deletedLabel) else it
            }.distinct()) }
        }
        "SETTLEMENT" -> {
            if (source["from"]?.jsonPrimitive?.content == displayName) next["from"] = JsonPrimitive(deletedLabel)
            if (source["to"]?.jsonPrimitive?.content == displayName) next["to"] = JsonPrimitive(deletedLabel)
        }
        "GROUP_MEMBER" -> if (source["userId"]?.jsonPrimitive?.content == userId.toString()) {
            next["username"] = JsonPrimitive("deleted-${userId.toString().take(6)}")
            next["displayName"] = JsonPrimitive(deletedLabel)
        }
    }
    return JsonObject(next)
}

internal fun deletedMemberLabel(userId: UUID): String = "Deleted member ${userId.toString().take(6)}"
