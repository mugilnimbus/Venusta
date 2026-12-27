package com.venusta.server.accounts

import com.venusta.server.auth.audit
import com.venusta.server.auth.revokeSessions
import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.database.first
import com.venusta.server.database.list
import com.venusta.server.database.uuid
import com.venusta.server.groups.removeFromGroups
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Deleting an account: into the Trash for [TRASH_DAYS] days, or at once with all its data. */
internal class AccountDeletion(private val database: Database) {
    /** Returns when the account will be deleted for good. */
    fun moveToTrash(userId: UUID): String = database.transaction { connection ->
        val purgeAfter = Instant.now().plus(TRASH_DAYS, ChronoUnit.DAYS)
        val changed = connection.execute(
            "UPDATE users SET status='TRASHED',deleted_at=now(),purge_after=?,updated_at=now() WHERE id=? AND status<>'TRASHED'", Timestamp.from(purgeAfter), userId
        )
        require(changed == 1) { "Account is already in Trash" }
        connection.revokeSessions(userId)
        connection.audit(userId, "ACCOUNT_TRASHED", "SELF")
        purgeAfter.toString()
    }

    /** Deletes the user and all personal records. Shared groups keep their entries without the user's name. */
    fun deletePermanently(username: String): Boolean = database.transaction { connection ->
        val (userId, displayName) = connection.first("SELECT id,display_name FROM users WHERE username=? FOR UPDATE", username.trim()) { it.uuid(1) to it.getString(2) }
            ?: return@transaction false
        connection.removeFromGroups(userId, displayName)
        connection.execute("DELETE FROM group_invites WHERE created_by_user_id=?", userId)
        connection.execute("DELETE FROM change_log WHERE scope_type='PERSONAL' AND scope_id=?", userId)
        connection.execute("DELETE FROM sync_entities WHERE scope_type='PERSONAL' AND scope_id=?", userId)
        connection.execute("DELETE FROM audit_events WHERE user_id=?", userId)
        // Both links go in one step. PostgreSQL would clear them one after the other, in an order that a restore changes,
        // and refuse a group entry that still names a session of this user.
        connection.execute(
            "UPDATE change_log SET actor_user_id=NULL,device_session_id=NULL WHERE actor_user_id=? OR device_session_id IN (SELECT id FROM device_sessions WHERE user_id=?)",
            userId, userId
        )
        connection.execute("DELETE FROM users WHERE id=?", userId)
        true
    }

    /** Deletes every account whose time in the Trash is over. */
    fun purgeExpired() {
        database.query { connection -> connection.list("SELECT username FROM users WHERE status='TRASHED' AND purge_after<=now()") { it.getString(1) } }
            .forEach(::deletePermanently)
    }

    private companion object { const val TRASH_DAYS = 90L }
}
