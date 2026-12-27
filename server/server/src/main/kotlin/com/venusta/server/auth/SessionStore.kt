package com.venusta.server.auth

import com.venusta.server.database.Database
import com.venusta.server.database.execute
import com.venusta.server.database.first
import com.venusta.server.database.uuid
import com.venusta.server.security.randomToken
import com.venusta.server.security.sha256
import java.sql.Connection
import java.util.UUID

/** The signed-in phones. Only hashes of their tokens are stored. */
internal class SessionStore(private val database: Database) {
    fun authenticate(accessToken: String): AuthUser? = database.query { it.findSession("access", accessToken) }

    /** Swaps a refresh token for new tokens; the old ones stop working. */
    fun refresh(refreshToken: String): TokenResponse? = database.transaction { connection ->
        val user = connection.findSession("refresh", refreshToken, lock = true) ?: return@transaction null
        val access = randomToken()
        val refresh = randomToken()
        connection.execute(
            """
            UPDATE device_sessions SET access_token_hash=?, access_expires_at=now()+interval '15 minutes',
            refresh_token_hash=?, refresh_expires_at=now()+interval '30 days', last_seen_at=now() WHERE id=?
            """.trimIndent(),
            sha256(access), sha256(refresh), user.sessionId
        )
        TokenResponse(access, refresh, ACCESS_TOKEN_SECONDS, user.toResponse())
    }

    fun revoke(sessionId: UUID) {
        database.transaction { it.execute("UPDATE device_sessions SET revoked_at=now() WHERE id=?", sessionId) }
    }
}

private const val ACCESS_TOKEN_SECONDS = 900

/** [kind] is the column of the token: access or refresh. */
private fun Connection.findSession(kind: String, token: String, lock: Boolean = false): AuthUser? = first(
    """
    SELECT u.id, u.username, u.display_name, s.id, u.kind FROM device_sessions s JOIN users u ON u.id=s.user_id
    WHERE s.${kind}_token_hash=? AND s.revoked_at IS NULL AND s.${kind}_expires_at>now() AND u.status='ACTIVE'${if (lock) " FOR UPDATE" else ""}
    """.trimIndent(),
    sha256(token)
) { AuthUser(it.uuid(1), it.getString(2), it.getString(3), it.uuid(4), it.getString(5) == GROUP_GUEST) }

/** Signs [user] in on one phone. */
internal fun Connection.createSession(user: AuthUser, deviceName: String): TokenResponse {
    val access = randomToken()
    val refresh = randomToken()
    execute(
        """
        INSERT INTO device_sessions(id,user_id,device_name,access_token_hash,access_expires_at,refresh_token_hash,refresh_expires_at)
        VALUES (?,?,?,?,now()+interval '15 minutes',?,now()+interval '30 days')
        """.trimIndent(),
        user.sessionId, user.userId, deviceName.trim().ifBlank { "Android phone" }, sha256(access), sha256(refresh)
    )
    return TokenResponse(access, refresh, ACCESS_TOKEN_SECONDS, user.toResponse())
}

/** Signs a user out everywhere. */
internal fun Connection.revokeSessions(userId: UUID) {
    execute("UPDATE device_sessions SET revoked_at=COALESCE(revoked_at,now()) WHERE user_id=?", userId)
}

/** Notes an account event. [detail] is a code, never a personal value. */
internal fun Connection.audit(userId: UUID?, type: String, detail: String) {
    execute("INSERT INTO audit_events(user_id,event_type,detail_code) VALUES (?,?,?)", userId, type, detail)
}
