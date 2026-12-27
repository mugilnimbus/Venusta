package com.venusta.server.accounts

import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticate
import com.venusta.server.http.AUTH_IDENTITY_POLICY
import com.venusta.server.http.AUTH_IP_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.PUBLIC_LOOKUP_POLICY
import com.venusta.server.http.clientAddress
import com.venusta.server.http.enforceRateLimit
import com.venusta.server.http.noStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** Creating an account and signing a phone in and out. */
internal fun Route.signInRoutes(sessions: SessionStore, accounts: AccountStore, limiter: AbuseLimiter) {
    post("/v1/auth/register") {
        val request = call.receive<RegisterRequest>()
        if (!call.enforceAuthLimits(limiter, "register", request.username)) return@post
        validateCredentials(request.username, request.password, request.displayName)
        call.respond(HttpStatusCode.Created, accounts.register(request))
    }

    // ADR 0011: someone with an account on another server joins one group hosted here.
    post("/v1/auth/register-guest") {
        val request = call.receive<GuestRegisterRequest>()
        if (!call.enforceAuthLimits(limiter, "register", request.username)) return@post
        validateCredentials(request.username, request.password, request.displayName)
        call.respond(HttpStatusCode.Created, accounts.registerGuest(request))
    }

    get("/v1/auth/username-availability") {
        if (!call.enforceRateLimit(limiter, "username-lookup", call.clientAddress(), PUBLIC_LOOKUP_POLICY)) return@get
        val username = call.request.queryParameters["username"].orEmpty().trim()
        val valid = isValidUsername(username)
        val available = valid && accounts.usernameAvailable(username)
        val message = when {
            username.isBlank() -> "Enter a username"
            !valid -> "Use 3-64 letters, numbers, dots, underscores, or hyphens"
            !available -> "Username is already taken"
            else -> "Username is available"
        }
        call.noStore()
        call.respond(UsernameAvailabilityResponse(username, available, valid, message))
    }

    post("/v1/auth/login") {
        val request = call.receive<LoginRequest>()
        if (!call.enforceAuthLimits(limiter, "login", request.username)) return@post
        call.respond(accounts.login(request) ?: return@post call.respond(HttpStatusCode.Unauthorized, ApiError("INVALID_CREDENTIALS", "Username or password is incorrect")))
    }

    post("/v1/auth/refresh") {
        val request = call.receive<RefreshRequest>()
        if (!call.enforceRateLimit(limiter, "refresh-ip", call.clientAddress(), AUTH_IP_POLICY) ||
            !call.enforceRateLimit(limiter, "refresh-token", request.refreshToken, AUTH_IDENTITY_POLICY)) return@post
        call.respond(sessions.refresh(request.refreshToken) ?: return@post call.respond(HttpStatusCode.Unauthorized, ApiError("SESSION_EXPIRED", "Please sign in again")))
    }

    post("/v1/auth/logout") {
        val user = call.authenticate(sessions) ?: return@post
        sessions.revoke(user.sessionId)
        call.respond(HttpStatusCode.NoContent)
    }
}

/** Limits both the address and the account name, so neither can be used to guess passwords. */
private suspend fun ApplicationCall.enforceAuthLimits(limiter: AbuseLimiter, operation: String, identity: String): Boolean =
    enforceRateLimit(limiter, "$operation-ip", clientAddress(), AUTH_IP_POLICY) &&
        enforceRateLimit(limiter, "$operation-identity", identity.trim().lowercase(), AUTH_IDENTITY_POLICY)
