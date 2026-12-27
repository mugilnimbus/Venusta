package com.venusta.server.auth

import java.util.UUID
import kotlinx.serialization.Serializable

/** The person behind a request, and the signed-in phone it came from. */
internal data class AuthUser(val userId: UUID, val username: String, val displayName: String, val sessionId: UUID, val guest: Boolean = false) {
    fun toResponse() = UserResponse(userId.toString(), username, displayName, groupGuest = guest)
}

/** [users].kind of someone who belongs to another server and shares only a group here (ADR 0011). */
internal const val GROUP_GUEST = "GROUP_GUEST"

@Serializable data class UserResponse(val id: String, val username: String, val displayName: String, val groupGuest: Boolean = false)

@Serializable data class TokenResponse(val accessToken: String, val refreshToken: String, val expiresInSeconds: Int, val user: UserResponse)
