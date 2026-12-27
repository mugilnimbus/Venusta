package com.venusta.server.dashboard

import com.venusta.server.auth.createSession
import com.venusta.server.http.ApiError
import com.venusta.server.http.noStore
import com.venusta.server.security.constantTimeEquals
import com.venusta.server.security.randomToken
import com.venusta.server.security.sha256
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.host
import io.ktor.server.response.respond
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/** Who may use the owner dashboard: a browser that gave the administrator key, or opened a one-time launch link. */
internal class DashboardAccess(private val adminKey: String) {
    private val launchTokens = ConcurrentHashMap<String, Instant>()
    private val sessions = ConcurrentHashMap<String, Instant>()

    fun createLaunchToken(candidate: String): String? {
        if (!constantTimeEquals(candidate, adminKey)) return null
        cleanup()
        return randomToken().also { launchTokens[sha256(it)] = Instant.now().plus(60, ChronoUnit.SECONDS) }
    }

    fun redeemLaunchToken(token: String): String? {
        cleanup()
        val expiry = launchTokens.remove(sha256(token)) ?: return null
        return if (expiry.isAfter(Instant.now())) createSession() else null
    }

    fun login(candidate: String): String? = if (constantTimeEquals(candidate, adminKey)) createSession() else null

    fun isAuthenticated(token: String?): Boolean {
        cleanup()
        return token?.let { sessions[sha256(it)]?.isAfter(Instant.now()) } == true
    }

    fun logout(token: String?) {
        token?.let { sessions.remove(sha256(it)) }
    }

    private fun createSession(): String = randomToken().also {
        sessions[sha256(it)] = Instant.now().plus(30, ChronoUnit.MINUTES)
    }

    private fun cleanup() {
        val now = Instant.now()
        launchTokens.entries.removeIf { !it.value.isAfter(now) }
        sessions.entries.removeIf { !it.value.isAfter(now) }
    }
}

private const val ADMIN_COOKIE = "venusta_dashboard_admin"

/** True for a signed-in owner. Anyone else gets 401. */
internal suspend fun ApplicationCall.requireOwner(access: DashboardAccess): Boolean {
    noStore()
    if (access.isAuthenticated(adminCookie())) return true
    respond(HttpStatusCode.Unauthorized, ApiError("ADMIN_SIGN_IN_REQUIRED", "Open the owner dashboard again or enter the administrator key"))
    return false
}

internal fun ApplicationCall.adminCookie(): String? = request.cookies[ADMIN_COOKIE]

internal fun ApplicationCall.setAdminCookie(value: String, publicServerUrl: String) {
    val secure = adminCookieRequiresSecure(request.host(), publicServerUrl)
    response.cookies.append(Cookie(ADMIN_COOKIE, value, maxAge = 1_800, path = "/", secure = secure, httpOnly = true, extensions = mapOf("SameSite" to "Strict")))
}

internal fun ApplicationCall.expireAdminCookie() {
    response.cookies.append(Cookie(ADMIN_COOKIE, "", maxAge = 0, path = "/", httpOnly = true, extensions = mapOf("SameSite" to "Strict")))
}

/** The server computer opens the dashboard over plain HTTP, where a browser drops a secure cookie. */
internal fun adminCookieRequiresSecure(requestHost: String, publicServerUrl: String): Boolean {
    val normalizedHost = requestHost.lowercase()
    val isLoopbackHost = normalizedHost in setOf("localhost", "127.0.0.1", "::1", "[::1]")
    return !isLoopbackHost && publicServerUrl.startsWith("https://", ignoreCase = true)
}
