package com.venusta.server.sync

import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticate
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.SYNC_POLICY
import com.venusta.server.http.enforceRateLimit
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** A push carries receipts, so its body may be large. */
internal const val MAX_SYNC_REQUEST_BYTES = 24L * 1024L * 1024L
private const val MAX_OPERATIONS = 100

internal fun Route.syncRoutes(sessions: SessionStore, records: SyncStore, limiter: AbuseLimiter) {
    post("/v1/sync/push") {
        val user = call.authenticate(sessions) ?: return@post
        if (!call.enforceRateLimit(limiter, "sync-push", user.sessionId.toString(), SYNC_POLICY)) return@post
        if (call.request.headers[HttpHeaders.ContentLength] == null) {
            return@post call.respond(HttpStatusCode.PayloadTooLarge, ApiError("PAYLOAD_TOO_LARGE", "Sync requests must include Content-Length and be at most 24 MB"))
        }
        val request = call.receive<SyncPushRequest>()
        require(request.operations.size <= MAX_OPERATIONS) { "At most $MAX_OPERATIONS operations may be pushed at once" }
        call.respond(SyncPushResponse(records.apply(user, request.operations)))
    }

    get("/v1/sync/pull") {
        val user = call.authenticate(sessions) ?: return@get
        if (!call.enforceRateLimit(limiter, "sync-pull", user.sessionId.toString(), SYNC_POLICY)) return@get
        call.respond(records.pull(user.userId, call.cursor(), call.pageSize()))
    }

    get("/v1/sync/bootstrap") {
        val user = call.authenticate(sessions) ?: return@get
        if (!call.enforceRateLimit(limiter, "sync-bootstrap", user.sessionId.toString(), SYNC_POLICY)) return@get
        call.respond(records.bootstrap(user.userId, call.cursor(), call.pageSize()))
    }
}

private fun ApplicationCall.cursor(): Long = request.queryParameters["after"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0
private fun ApplicationCall.pageSize(): Int = request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200
