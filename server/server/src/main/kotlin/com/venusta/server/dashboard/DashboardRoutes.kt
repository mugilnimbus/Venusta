package com.venusta.server.dashboard

import com.venusta.server.ServerConfig
import com.venusta.server.accounts.AccountDeletion
import com.venusta.server.accounts.AccountStore
import com.venusta.server.accounts.RegistrationInvites
import com.venusta.server.accounts.isValidUsername
import com.venusta.server.auth.newInvite
import com.venusta.server.http.ADMIN_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.clientAddress
import com.venusta.server.http.enforceRateLimit
import com.venusta.server.http.noStore
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

@Serializable data class DashboardConfig(val version: String, val serverUrl: String)

@Serializable data class DashboardLaunchResponse(val token: String)

@Serializable data class DashboardRedeemRequest(val token: String)

@Serializable data class DashboardAdminLoginRequest(val adminKey: String)

@Serializable data class DashboardInviteRequest(val serverUrl: String = "", val expiresInHours: Int = 24, val maxUses: Int = 1)

@Serializable data class DashboardInviteResponse(val code: String, val expiresAt: String, val deepLink: String)

@Serializable data class DashboardUserStatusRequest(val enabled: Boolean)

@Serializable data class DashboardDeleteUserRequest(val confirmation: String)

/** Signing the owner in to the dashboard, and what the page needs before that. */
internal fun Route.dashboardSignInRoutes(config: ServerConfig, access: DashboardAccess, limiter: AbuseLimiter) {
    suspend fun ApplicationCall.refuse(message: String) = respond(HttpStatusCode.Unauthorized, ApiError("UNAUTHORIZED", message))

    get("/v1/dashboard/config") {
        call.noStore()
        call.respond(DashboardConfig(config.buildVersion, config.publicServerUrl))
    }
    get("/v1/dashboard/qr.svg") {
        val value = call.request.queryParameters["value"]?.trim().orEmpty()
        require(value.length in 1..1_024) { "QR value must be 1-1024 characters" }
        call.noStore()
        call.respondText(qrSvg(value), ContentType.Image.SVG)
    }
    post("/v1/dashboard/admin/launch") {
        if (!call.enforceRateLimit(limiter, "dashboard-launch", call.clientAddress(), ADMIN_POLICY)) return@post
        val token = access.createLaunchToken(call.request.headers["X-Admin-Key"].orEmpty()) ?: return@post call.refuse("Administrator key is invalid")
        call.noStore()
        call.respond(DashboardLaunchResponse(token))
    }
    post("/v1/dashboard/admin/redeem") {
        val request = call.receive<DashboardRedeemRequest>()
        if (!call.enforceRateLimit(limiter, "dashboard-redeem", "${call.clientAddress()}:${request.token}", ADMIN_POLICY)) return@post
        val session = access.redeemLaunchToken(request.token) ?: return@post call.refuse("Dashboard launch link is invalid or expired")
        call.setAdminCookie(session, config.publicServerUrl)
        call.respond(HttpStatusCode.NoContent)
    }
    post("/v1/dashboard/admin/login") {
        val request = call.receive<DashboardAdminLoginRequest>()
        if (!call.enforceRateLimit(limiter, "dashboard-login", call.clientAddress(), ADMIN_POLICY)) return@post
        val session = access.login(request.adminKey) ?: return@post call.refuse("Administrator key is invalid")
        call.setAdminCookie(session, config.publicServerUrl)
        call.respond(HttpStatusCode.NoContent)
    }
    post("/v1/dashboard/admin/logout") {
        access.logout(call.adminCookie())
        call.expireAdminCookie()
        call.respond(HttpStatusCode.NoContent)
    }
}

/** The owner's view of the accounts on this server. */
internal fun Route.dashboardAccountRoutes(config: ServerConfig, access: DashboardAccess, accounts: AccountStore, deletion: AccountDeletion, invites: RegistrationInvites) {
    suspend fun ApplicationCall.unknownUser() = respond(HttpStatusCode.NotFound, ApiError("USER_NOT_FOUND", "User account was not found"))
    fun ApplicationCall.username() = parameters["username"].orEmpty().trim().also { require(isValidUsername(it)) { "Enter a valid username" } }

    get("/v1/dashboard/admin/summary") {
        if (!call.requireOwner(access)) return@get
        deletion.purgeExpired()
        call.respond(accounts.overview())
    }
    post("/v1/dashboard/admin/registration-invites") {
        if (!call.requireOwner(access)) return@post
        val request = call.receive<DashboardInviteRequest>()
        val serverUrl = normalizeServerUrl(request.serverUrl.ifBlank { config.publicServerUrl })
        val hours = request.expiresInHours.coerceIn(1, 168)
        val invite = newInvite(20, hours)
        invites.create(invite.code, hours, request.maxUses.coerceIn(1, 20))
        call.respond(HttpStatusCode.Created, DashboardInviteResponse(invite.code, invite.expiresAt, enrollmentDeepLink(serverUrl, invite.code)))
    }
    post("/v1/dashboard/admin/users/{username}/status") {
        if (!call.requireOwner(access)) return@post
        if (!accounts.setEnabled(call.username(), call.receive<DashboardUserStatusRequest>().enabled)) return@post call.unknownUser()
        call.respond(accounts.overview())
    }
    delete("/v1/dashboard/admin/users/{username}") {
        if (!call.requireOwner(access)) return@delete
        val username = call.username()
        require(call.receive<DashboardDeleteUserRequest>().confirmation.equals(username, true)) { "Type the username exactly to confirm permanent deletion" }
        if (!deletion.deletePermanently(username)) return@delete call.unknownUser()
        call.respond(accounts.overview())
    }
}
