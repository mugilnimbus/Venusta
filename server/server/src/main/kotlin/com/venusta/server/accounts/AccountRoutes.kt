package com.venusta.server.accounts

import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticate
import com.venusta.server.auth.newInvite
import com.venusta.server.http.ADMIN_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.clientAddress
import com.venusta.server.http.enforceRateLimit
import com.venusta.server.security.constantTimeEquals
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** What a signed-in user can do with the own account. */
internal fun Route.accountRoutes(sessions: SessionStore, accounts: AccountStore, deletion: AccountDeletion, limiter: AbuseLimiter) {
    get("/v1/me") {
        val user = call.authenticate(sessions) ?: return@get
        call.respond(user.toResponse())
    }

    post("/v1/me/profile") {
        val user = call.authenticate(sessions) ?: return@post
        val request = call.receive<UpdateProfileRequest>()
        validateDisplayName(request.displayName)
        call.respond(accounts.updateDisplayName(user, request.displayName.trim()))
    }

    delete("/v1/me/account") {
        val user = call.authenticate(sessions) ?: return@delete
        val request = call.receive<DeleteOwnAccountRequest>()
        if (!call.enforceRateLimit(limiter, "delete-account", user.userId.toString(), ADMIN_POLICY)) return@delete
        require(request.username.trim().equals(user.username, true)) { "Type your username exactly to confirm" }
        if (!accounts.verifyPassword(user.userId, request.password)) {
            return@delete call.respond(HttpStatusCode.Forbidden, ApiError("INVALID_PASSWORD", "Password is incorrect"))
        }
        when (request.mode.uppercase()) {
            "TRASH" -> call.respond(AccountDeletionResponse("TRASHED", deletion.moveToTrash(user.userId)))
            "PERMANENT" -> {
                deletion.deletePermanently(user.username)
                call.respond(AccountDeletionResponse("DELETED", null))
            }
            else -> throw IllegalArgumentException("Deletion mode must be TRASH or PERMANENT")
        }
    }
}

/** Invitations to this server: by the owner with the administrator key, or by a user from the app. */
internal fun Route.registrationInviteRoutes(sessions: SessionStore, invites: RegistrationInvites, adminKey: String, limiter: AbuseLimiter) {
    post("/v1/admin/registration-invites") {
        if (!call.enforceRateLimit(limiter, "admin-api", call.clientAddress(), ADMIN_POLICY)) return@post
        if (!constantTimeEquals(call.request.headers["X-Admin-Key"] ?: "", adminKey)) {
            return@post call.respond(HttpStatusCode.Unauthorized, ApiError("UNAUTHORIZED", "Administrator key is invalid"))
        }
        val request = runCatching { call.receive<AdminInviteRequest>() }.getOrDefault(AdminInviteRequest())
        val hours = request.expiresInHours.coerceIn(1, 168)
        val invite = newInvite(20, hours)
        invites.create(invite.code, hours, request.maxUses.coerceIn(1, 20))
        call.respond(HttpStatusCode.Created, invite)
    }

    post("/v1/registration-invites") {
        val user = call.authenticate(sessions) ?: return@post
        if (user.guest) return@post call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "A group guest cannot invite new users to this server"))
        val request = runCatching { call.receive<UserInviteRequest>() }.getOrDefault(UserInviteRequest())
        val hours = request.expiresInHours.coerceIn(1, 72)
        val invite = newInvite(20, hours)
        if (!invites.createByUser(user, invite.code, hours)) {
            return@post call.respond(HttpStatusCode.TooManyRequests, ApiError("INVITE_LIMIT", "You can create up to ${RegistrationInvites.DAILY_LIMIT} account invitations per day"))
        }
        call.respond(HttpStatusCode.Created, invite)
    }
}
