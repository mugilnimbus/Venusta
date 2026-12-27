package com.venusta.server.auth

import com.venusta.server.http.ApiError
import com.venusta.server.http.noStore
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond

/** The signed-in user of this request. Without a valid token it answers 401 and returns null. */
internal suspend fun ApplicationCall.authenticate(sessions: SessionStore): AuthUser? {
    val token = request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ", true) }?.substringAfter(' ')?.trim()
    val user = token?.let(sessions::authenticate)
    if (user == null) respond(HttpStatusCode.Unauthorized, ApiError("UNAUTHORIZED", "A valid access token is required"))
    return user
}

/** Like [authenticate], for a [service] that is only for this server's own users, not for group guests (ADR 0011). */
internal suspend fun ApplicationCall.authenticateOwnUser(sessions: SessionStore, service: String): AuthUser? {
    val user = authenticate(sessions) ?: return null
    noStore()
    if (!user.guest) return user
    respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "$service is not available to group guests"))
    return null
}
