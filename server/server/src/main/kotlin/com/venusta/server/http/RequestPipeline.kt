package com.venusta.server.http

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.respond
import io.ktor.util.AttributeKey
import org.slf4j.event.Level

private val StartedAtKey = AttributeKey<Long>("startedAt")
private val RecordedKey = AttributeKey<Boolean>("metricsRecorded")

private val ApplicationCall.path get() = request.local.uri.substringBefore('?')
private val ApplicationCall.elapsedMillis get() = attributes.getOrNull(StartedAtKey)?.let { (System.nanoTime() - it) / 1_000_000 }

/** Issue #17: one request ID per call, in every log line and in the answer, so a user can report it. */
internal fun Application.installRequestLog() {
    intercept(ApplicationCallPipeline.Setup) {
        val id = requestIdFor(call.request.headers[REQUEST_ID_HEADER])
        call.attributes.put(RequestIdKey, id)
        call.response.headers.append(REQUEST_ID_HEADER, id)
        call.attributes.put(StartedAtKey, System.nanoTime())
    }
    install(CallLogging) {
        level = Level.INFO
        mdc("requestId") { it.requestId }
        // key=value, the path without its query, and no headers or bodies: no secrets or ledger values.
        format { call ->
            "event=request method=${call.request.local.method.value} path=${logValue(call.path)} status=${call.response.status()?.value ?: 0} duration_ms=${call.elapsedMillis ?: -1}"
        }
    }
}

/** Issue #18: calls [record] once for each answer, with the method, path, status and milliseconds. */
internal fun Application.onEveryAnswer(record: (String, String, Int, Long) -> Unit) {
    sendPipeline.intercept(ApplicationSendPipeline.After) {
        if (call.attributes.contains(RecordedKey)) return@intercept
        call.attributes.put(RecordedKey, true)
        record(call.request.local.method.value, call.path, call.response.status()?.value ?: 200, call.elapsedMillis ?: 0)
    }
}

/** Every failure becomes an [ApiError]. An unexpected one is logged and answered without details. */
internal fun Application.installErrorAnswers() {
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ApiError("INVALID_REQUEST", cause.message ?: "Invalid request"))
        }
        exception<Throwable> { call, cause ->
            this@installErrorAnswers.environment.log.error("event=unhandled_failure request_id=${call.requestId} type=${cause.javaClass.simpleName}", cause)
            call.respond(HttpStatusCode.InternalServerError, ApiError("INTERNAL_ERROR", "The server could not complete the request"))
        }
    }
}

private const val MAX_BODY_BYTES = 64L * 1024L

/** Refuses a request before its body is read. [largeBodies] names the few paths that may carry more than 64 KB. */
internal fun Application.installRequestChecks(largeBodies: Map<String, Long>) {
    intercept(ApplicationCallPipeline.Plugins) {
        // Issue #5: through Tailscale, the owner dashboard exists only for the owner's own login.
        if (isDashboardPath(call.path) && !call.trustedProxy.dashboardAllowed(call.request.local.remoteAddress) { call.request.headers[it] }) {
            call.respond(HttpStatusCode.NotFound, ApiError("NOT_FOUND", "Not found"))
            finish()
            return@intercept
        }
        val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        // A chunked body has no declared size, so it could be any length; clients send Content-Length.
        val chunked = call.request.headers[HttpHeaders.TransferEncoding] != null
        if (chunked || (declared != null && declared > (largeBodies[call.path] ?: MAX_BODY_BYTES))) {
            call.respond(HttpStatusCode.PayloadTooLarge, ApiError("PAYLOAD_TOO_LARGE", "The request body is too large"))
            finish()
        }
    }
}
