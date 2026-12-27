package com.venusta.server.accounts

import com.venusta.server.auth.AuthUser
import com.venusta.server.auth.GROUP_GUEST
import com.venusta.server.auth.TokenResponse
import com.venusta.server.auth.UserResponse
import com.venusta.server.auth.audit
import com.venusta.server.auth.createSession
import com.venusta.server.auth.revokeSessions
import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.database.exists
import com.venusta.server.database.first
import com.venusta.server.database.list
import com.venusta.server.database.uuid
import com.venusta.server.groups.joinGroup
import com.venusta.server.security.Passwords
import com.venusta.server.security.randomToken
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID

/** The people with an account on this server. */
internal class AccountStore(private val database: Database) {
    fun usernameAvailable(username: String): Boolean = database.query { !it.exists("SELECT 1 FROM users WHERE username=?", username.trim()) }

    /** Creates an account with an invitation from this server and signs the phone in. */
    fun register(request: RegisterRequest): TokenResponse = database.transaction { connection ->
        connection.useRegistrationInvite(request.inviteCode)
        val user = connection.addUser(request.username, request.displayName, request.password)
        connection.audit(user.userId, "REGISTER", "SUCCESS")
        connection.createSession(user, request.deviceName)
    }

    /** Creates a group guest and joins it to the invitation's group in one transaction. */
    fun registerGuest(request: GuestRegisterRequest): TokenResponse = database.transaction { connection ->
        val user = connection.addUser(request.username, request.displayName, request.password, guest = true)
        // The join is written as a change by this new session, so the session comes first.
        val tokens = connection.createSession(user, request.deviceName)
        connection.joinGroup(user, request.groupInviteCode) ?: throw IllegalArgumentException("Invitation is invalid or expired")
        connection.audit(user.userId, "REGISTER_GUEST", "SUCCESS")
        tokens
    }

    fun login(request: LoginRequest): TokenResponse? = database.transaction { connection ->
        val found = connection.first("SELECT id, username, display_name, kind, password_hash FROM users WHERE username=? AND status='ACTIVE'", request.username.trim()) {
            AuthUser(it.uuid(1), it.getString(2), it.getString(3), UUID.randomUUID(), it.getString(4) == GROUP_GUEST) to it.getString(5)
        }
        val matches = Passwords.verify(found?.second ?: TIMING_DUMMY_HASH, request.password)
        connection.audit(found?.first?.userId, "LOGIN", if (found != null && matches) "SUCCESS" else "FAILED")
        if (found != null && matches) connection.createSession(found.first, request.deviceName) else null
    }

    fun verifyPassword(userId: UUID, password: String): Boolean = database.query { connection ->
        connection.first("SELECT password_hash FROM users WHERE id=?", userId) { it.getString(1) }?.let { Passwords.verify(it, password) } == true
    }

    fun updateDisplayName(user: AuthUser, displayName: String): UserResponse = database.transaction { connection ->
        connection.execute("UPDATE users SET display_name=?, updated_at=now() WHERE id=?", displayName, user.userId)
        connection.audit(user.userId, "PROFILE_UPDATED", "SUCCESS")
        user.copy(displayName = displayName).toResponse()
    }

    /** The server owner's account: the first active account created on this server. */
    fun ownerId(): UUID? = database.query { connection ->
        connection.first("SELECT id FROM users WHERE status = 'ACTIVE' AND deleted_at IS NULL AND kind = 'FULL' ORDER BY created_at, id LIMIT 1") { it.uuid(1) }
    }

    /** Blocks or restores an account. A blocked account is signed out everywhere. Returns false for an unknown username. */
    fun setEnabled(username: String, enabled: Boolean): Boolean = database.transaction { connection ->
        val userId = connection.first("SELECT id FROM users WHERE username=? FOR UPDATE", username.trim()) { it.uuid(1) } ?: return@transaction false
        connection.execute("UPDATE users SET status=?, deleted_at=NULL, purge_after=NULL, updated_at=now() WHERE id=?", if (enabled) "ACTIVE" else "DISABLED", userId)
        if (!enabled) connection.revokeSessions(userId)
        connection.audit(userId, if (enabled) "ACCOUNT_RESTORED" else "ACCOUNT_DISABLED", "ADMIN")
        true
    }

    fun overview(): AccountsOverview = database.query { connection ->
        fun count(sql: String) = connection.first("SELECT count(*) FROM $sql") { it.getInt(1) } ?: 0
        AccountsOverview(
            users = count("users WHERE status='ACTIVE'"),
            disabledUsers = count("users WHERE status='DISABLED'"),
            trashedUsers = count("users WHERE status='TRASHED'"),
            activeSessions = count("device_sessions WHERE revoked_at IS NULL AND refresh_expires_at>now()"),
            availableInvites = count("registration_invites WHERE revoked_at IS NULL AND expires_at>now() AND use_count<max_uses"),
            accounts = connection.list(
                """
                SELECT u.username, u.display_name, u.status, u.created_at,
                    count(s.id) FILTER (WHERE s.revoked_at IS NULL AND s.refresh_expires_at>now()), u.purge_after
                FROM users u LEFT JOIN device_sessions s ON s.user_id=u.id
                GROUP BY u.id, u.username, u.display_name, u.status, u.created_at, u.purge_after
                ORDER BY u.created_at DESC LIMIT 100
                """.trimIndent()
            ) { AccountOverview(it.getString(1), it.getString(2), it.getString(3), it.getTimestamp(4).toInstant().toString(), it.getInt(5), it.getTimestamp(6)?.toInstant()?.toString()) }
        )
    }
}

/** Login checks an unknown username against this hash, so it takes as long as a wrong password. */
private val TIMING_DUMMY_HASH: String by lazy { Passwords.hash(randomToken()) }

private fun Connection.addUser(username: String, displayName: String, password: String, guest: Boolean = false): AuthUser {
    val user = AuthUser(UUID.randomUUID(), username.trim(), displayName.trim(), UUID.randomUUID(), guest)
    try {
        execute(
            "INSERT INTO users(id, username, display_name, password_hash, kind) VALUES (?, ?, ?, ?, ?)",
            user.userId, user.username, user.displayName, Passwords.hash(password), if (guest) GROUP_GUEST else "FULL"
        )
    } catch (error: SQLException) {
        if (error.sqlState == UNIQUE_VIOLATION) throw IllegalArgumentException("Username is already taken")
        throw error
    }
    return user
}

private const val UNIQUE_VIOLATION = "23505"
