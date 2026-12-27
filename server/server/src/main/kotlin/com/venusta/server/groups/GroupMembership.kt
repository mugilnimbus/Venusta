package com.venusta.server.groups

import com.venusta.server.auth.AuthUser
import com.venusta.server.changes.RecordKey
import com.venusta.server.changes.appendChange
import com.venusta.server.database.execute
import com.venusta.server.database.exists
import com.venusta.server.database.first
import com.venusta.server.database.uuid
import com.venusta.server.security.sha256
import java.sql.Connection
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun Connection.groupExists(groupId: UUID): Boolean = exists("SELECT 1 FROM finance_groups WHERE id=?", groupId)

internal fun Connection.isActiveMember(userId: UUID, groupId: UUID): Boolean = exists("$ACTIVE_MEMBER", groupId, userId)

internal fun Connection.isGroupAdmin(userId: UUID, groupId: UUID): Boolean = exists("$ACTIVE_MEMBER AND gm.role='ADMIN'", groupId, userId)

private val ACTIVE_MEMBER = """
    SELECT 1 FROM group_members gm JOIN finance_groups g ON g.id=gm.group_id
    WHERE gm.group_id=? AND gm.user_id=? AND gm.left_at IS NULL AND g.deleted_at IS NULL
""".trimIndent()

/** Creates the group with [founder] as its administrator. Returns false when it already exists. */
internal fun Connection.createGroup(groupId: UUID, founder: UUID): Boolean {
    val created = execute("INSERT INTO finance_groups(id,created_by_user_id) VALUES (?,?) ON CONFLICT(id) DO NOTHING", groupId, founder) == 1
    if (created) execute("INSERT INTO group_members(group_id,user_id,role) VALUES (?,?,'ADMIN') ON CONFLICT(group_id,user_id) DO NOTHING", groupId, founder)
    return created
}

private class GroupInvite(val id: UUID, val groupId: UUID, val maxUses: Int, val useCount: Int)

/** Uses an invitation: [user] becomes a member and every member's phone hears about it. Returns the group, or null for a bad code. */
internal fun Connection.joinGroup(user: AuthUser, code: String): UUID? {
    val invite = first(
        """
        SELECT gi.id, gi.group_id, gi.max_uses, gi.use_count FROM group_invites gi JOIN finance_groups g ON g.id=gi.group_id
        WHERE gi.code_hash=? AND gi.revoked_at IS NULL AND gi.expires_at>now() AND g.deleted_at IS NULL FOR UPDATE OF gi
        """.trimIndent(),
        sha256(code)
    ) { GroupInvite(it.uuid(1), it.uuid(2), it.getInt(3), it.getInt(4)) }
    if (invite == null || invite.useCount >= invite.maxUses) return null
    execute(
        "INSERT INTO group_members(group_id,user_id,role) VALUES (?,?,'MEMBER') ON CONFLICT(group_id,user_id) DO UPDATE SET left_at=NULL, joined_at=now()",
        invite.groupId, user.userId
    )
    execute("UPDATE group_invites SET use_count=use_count+1 WHERE id=?", invite.id)
    val member = buildJsonObject { put("userId", user.userId.toString()); put("username", user.username); put("displayName", user.displayName) }
    val seq = appendChange(RecordKey("GROUP", invite.groupId, "GROUP_MEMBER", user.userId), "UPSERT", 1, member, user)
    execute("UPDATE group_members SET server_seq=? WHERE group_id=? AND user_id=?", seq, invite.groupId, user.userId)
    return invite.groupId
}
