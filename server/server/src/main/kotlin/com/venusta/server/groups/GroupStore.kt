package com.venusta.server.groups

import com.venusta.server.auth.AuthUser
import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.security.sha256
import java.util.UUID

/** Shared groups: who may invite, and how someone joins. */
internal class GroupStore(private val database: Database) {
    fun isAdmin(userId: UUID, groupId: UUID): Boolean = database.query { it.isGroupAdmin(userId, groupId) }

    fun createInvite(userId: UUID, groupId: UUID, code: String, expiresHours: Int) {
        database.transaction {
            it.execute(
                "INSERT INTO group_invites(id, group_id, code_hash, created_by_user_id, expires_at) VALUES (?, ?, ?, ?, now()+(? || ' hours')::interval)",
                UUID.randomUUID(), groupId, sha256(code), userId, expiresHours
            )
        }
    }

    fun acceptInvite(user: AuthUser, code: String): UUID? = database.transaction { it.joinGroup(user, code) }
}
