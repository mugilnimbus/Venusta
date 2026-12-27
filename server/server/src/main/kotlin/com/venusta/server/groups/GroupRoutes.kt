package com.venusta.server.groups

import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticate
import com.venusta.server.auth.newInvite
import com.venusta.server.http.AUTH_IDENTITY_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.asUuid
import com.venusta.server.http.enforceRateLimit
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

@Serializable data class GroupInviteRequest(val expiresInHours: Int = 72)

@Serializable data class AcceptInviteRequest(val code: String)

@Serializable data class AcceptInviteResponse(val groupId: String, val bootstrapRequired: Boolean)

internal fun Route.groupRoutes(sessions: SessionStore, groups: GroupStore, limiter: AbuseLimiter) {
    post("/v1/groups/{groupId}/invites") {
        val user = call.authenticate(sessions) ?: return@post
        val groupId = call.parameters["groupId"].asUuid("groupId")
        if (!groups.isAdmin(user.userId, groupId)) {
            return@post call.respond(HttpStatusCode.Forbidden, ApiError("FORBIDDEN", "Only a group administrator can invite members"))
        }
        val request = runCatching { call.receive<GroupInviteRequest>() }.getOrDefault(GroupInviteRequest())
        val hours = request.expiresInHours.coerceIn(1, 168)
        val invite = newInvite(16, hours)
        groups.createInvite(user.userId, groupId, invite.code, hours)
        call.respond(HttpStatusCode.Created, invite)
    }

    post("/v1/group-invites/accept") {
        val user = call.authenticate(sessions) ?: return@post
        val request = call.receive<AcceptInviteRequest>()
        if (!call.enforceRateLimit(limiter, "group-invite", user.userId.toString(), AUTH_IDENTITY_POLICY)) return@post
        val groupId = groups.acceptInvite(user, request.code)
            ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("INVALID_INVITE", "The invitation is invalid, expired, or already used"))
        call.respond(AcceptInviteResponse(groupId.toString(), true))
    }
}
