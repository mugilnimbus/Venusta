package com.venusta.server.accounts

import com.venusta.server.auth.AuthUser
import com.venusta.server.auth.audit
import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.database.first
import com.venusta.server.database.uuid
import com.venusta.server.security.sha256
import java.sql.Connection
import java.util.UUID

/** One-time codes that let someone create an account on this server. */
internal class RegistrationInvites(private val database: Database) {
    fun create(code: String, expiresHours: Int, maxUses: Int) {
        database.transaction { it.addInvite(code, expiresHours, maxUses, createdBy = null) }
    }

    /** An invitation from a user. Returns false after [DAILY_LIMIT] in 24 hours. */
    fun createByUser(user: AuthUser, code: String, expiresHours: Int): Boolean = database.transaction { connection ->
        val recent = connection.first(
            "SELECT count(*) FROM audit_events WHERE user_id=? AND event_type='REGISTRATION_INVITE_CREATED' AND created_at>now()-interval '24 hours'", user.userId
        ) { it.getInt(1) } ?: 0
        if (recent >= DAILY_LIMIT) return@transaction false
        connection.addInvite(code, expiresHours, maxUses = 1, createdBy = user.userId)
        connection.audit(user.userId, "REGISTRATION_INVITE_CREATED", "USER")
        true
    }

    companion object { const val DAILY_LIMIT = 5 }
}

private fun Connection.addInvite(code: String, expiresHours: Int, maxUses: Int, createdBy: UUID?) = execute(
    "INSERT INTO registration_invites(id, code_hash, expires_at, max_uses, created_by_user_id) VALUES (?, ?, now() + (? || ' hours')::interval, ?, ?)",
    UUID.randomUUID(), sha256(code), expiresHours, maxUses, createdBy
)

/** Uses the invitation once, or fails when it is unknown, expired or used up. */
internal fun Connection.useRegistrationInvite(code: String) {
    val (id, unused) = first("SELECT id, use_count<max_uses FROM registration_invites WHERE code_hash=? AND revoked_at IS NULL AND expires_at>now() FOR UPDATE", sha256(code)) {
        it.uuid(1) to it.getBoolean(2)
    } ?: throw IllegalArgumentException("Invitation is invalid or expired")
    require(unused) { "Invitation has already been used" }
    execute("UPDATE registration_invites SET use_count=use_count+1 WHERE id=?", id)
}
