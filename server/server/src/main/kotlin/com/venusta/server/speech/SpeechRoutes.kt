package com.venusta.server.speech

import com.venusta.server.auth.AuthUser
import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticateOwnUser
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.RateLimitPolicy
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable internal data class SpeechStatus(val available: Boolean)

@Serializable internal data class SpeechText(val text: String)

/** The phone sends the growing recording about every 1.5 seconds while you speak. */
internal val SPEECH_POLICY = RateLimitPolicy(120, 60)

/**
 * Speech to text for the assistant's microphone. Audio goes from the phone to this server only, is held in
 * memory for the one request, and is never stored or logged; neither is the text.
 */
internal fun Route.speechRoutes(sessions: SessionStore, limiter: AbuseLimiter, engine: SpeechEngine) {
    suspend fun ApplicationCall.speechUser(key: String): AuthUser? =
        authenticateOwnUser(sessions, "Server speech")?.takeIf { enforceRateLimit(limiter, key, it.sessionId.toString(), SPEECH_POLICY) }

    get("/v1/speech/status") {
        call.speechUser("speech-status") ?: return@get
        call.respond(SpeechStatus(withContext(Dispatchers.IO) { engine.available() }))
    }

    post("/v1/speech/transcribe") {
        call.speechUser("speech-transcribe") ?: return@post
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        speechBodyProblem(length)?.let { problem ->
            val status = if (problem.code == "PAYLOAD_TOO_LARGE") HttpStatusCode.PayloadTooLarge else HttpStatusCode.BadRequest
            return@post call.respond(status, problem)
        }
        val pcm = call.receive<ByteArray>()
        if (pcm.size.toLong() != length) return@post call.respond(HttpStatusCode.BadRequest, ApiError("BAD_AUDIO", "The audio was cut off"))
        val text = withContext(Dispatchers.IO) { engine.transcribe(pcm, speechLanguage(call.request.queryParameters["language"])) }
            ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("SPEECH_UNAVAILABLE", "Server speech is not running"))
        call.respond(SpeechText(text))
    }
}
