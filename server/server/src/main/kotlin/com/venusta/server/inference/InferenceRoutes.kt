package com.venusta.server.inference

import com.venusta.server.auth.AuthUser
import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticateOwnUser
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.ApiError
import com.venusta.server.http.INFERENCE_POLICY
import com.venusta.server.http.enforceRateLimit
import com.venusta.server.http.requestId
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.log
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private const val MAX_INFERENCE_REQUEST_BYTES = 256 * 1024
private const val UPSTREAM_IDLE_MILLIS = 120_000L

/** The assistant on this server. Chats use the Responses API (ADR 0013); older apps open a session first. */
internal fun Route.inferenceRoutes(sessions: SessionStore, limiter: AbuseLimiter, chats: InferenceSessionRegistry, engine: EngineClient, models: InferenceAdminService) {
    suspend fun ApplicationCall.aiUser() = authenticateOwnUser(sessions, "Server AI")
    suspend fun ApplicationCall.withinLimit(user: AuthUser, name: String) = enforceRateLimit(limiter, name, user.sessionId.toString(), INFERENCE_POLICY)

    get("/v1/inference/status") {
        val user = call.aiUser() ?: return@get
        if (!call.withinLimit(user, "inference-status")) return@get
        call.respond(chats.status(user.userId, models.stateOrLoad(), models.settings().contextTokens))
    }

    post("/v1/inference/sessions") {
        val user = call.aiUser() ?: return@post
        if (!call.withinLimit(user, "inference-open")) return@post
        if (models.stateOrLoad() != ModelState.READY) return@post call.preparing()
        val session = chats.open(user.userId, call.receive<InferenceSessionOpenRequest>(), models.settings())
        call.respond(HttpStatusCode.Created, InferenceSessionOpenResponse(session.id, "open", session.settings.contextTokens))
    }

    post("/v1/inference/sessions/{sessionId}/cancel") {
        val user = call.aiUser() ?: return@post
        chats.cancel(user.userId, call.parameters["sessionId"].orEmpty())
        call.respond(HttpStatusCode.Accepted, buildJsonObject { put("status", "cancelled") })
    }

    delete("/v1/inference/sessions/{sessionId}") {
        val user = call.aiUser() ?: return@delete
        chats.close(user.userId, call.parameters["sessionId"].orEmpty())
        call.respond(HttpStatusCode.NoContent)
    }

    delete("/v1/responses/{responseId}") {
        val user = call.aiUser() ?: return@delete
        val responseId = call.parameters["responseId"].orEmpty()
        val sessionId = chats.sessionForResponse(user.userId, responseId)
            ?: return@delete call.respond(HttpStatusCode.NotFound, ApiError("RESPONSE_NOT_FOUND", "No open chat has that response id"))
        chats.close(user.userId, sessionId)
        call.respond(buildJsonObject { put("id", responseId); put("object", "response.deleted"); put("deleted", true) })
    }

    post("/v1/responses") {
        val user = call.aiUser() ?: return@post
        if (!call.withinLimit(user, "inference-response")) return@post
        val raw = call.receiveText()
        if (raw.encodeToByteArray().size > MAX_INFERENCE_REQUEST_BYTES) {
            return@post call.respond(HttpStatusCode.PayloadTooLarge, ApiError("PAYLOAD_TOO_LARGE", "Responses requests are limited to 256 KB"))
        }
        val request = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrElse { throw IllegalArgumentException("Responses request must be a JSON object") }
        // A chat is named by the X-Venusta-Session-Id header (older apps), by previous_response_id, or opened by this request.
        val headerSession = call.request.headers["X-Venusta-Session-Id"].orEmpty()
        val previousResponse = request.text("previous_response_id").orEmpty()
        if (headerSession.isBlank() && previousResponse.isBlank()) {
            if (models.stateOrLoad() != ModelState.READY) return@post call.preparing()
            val opening = openingFromResponsesRequest(request)
            val opened = chats.open(user.userId, opening.request, models.settings())
            opened.history.seed(opening.history)
            var answered = false
            try {
                answered = call.answer(user, chats, engine, opened.id, opening.input)
            } finally {
                // The app cannot name a chat that never answered.
                if (!answered) chats.close(user.userId, opened.id)
            }
            return@post
        }
        val sessionId = headerSession.ifBlank { chats.sessionForResponse(user.userId, previousResponse) }
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("PREVIOUS_RESPONSE_NOT_FOUND", "previous_response_id is unknown, superseded or closed"))
        require((request["tools"] as? JsonArray).isNullOrEmpty()) { "Tools are fixed when a chat opens; send them only in its first request" }
        call.answer(user, chats, engine, sessionId, request["input"])
    }
}

private suspend fun ApplicationCall.preparing() =
    respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UNAVAILABLE", "The assistant is preparing. Try again shortly."))

/**
 * Whether the model can answer. If not, this starts loading it: the app opens no chat before the model is ready,
 * so a model unloaded by another job would otherwise leave the assistant "preparing" for good.
 */
private suspend fun InferenceAdminService.stateOrLoad(): ModelState = withContext(Dispatchers.IO) {
    activeModelState().also { state -> if (state != ModelState.READY) runCatching { requestActiveModelLoad() } }
}

/** A turn is the user's text, or the results of the model's native tool calls (ADR 0012). */
private fun turnItems(input: JsonElement?): List<JsonObject> = toolOutputInput(input) ?: run {
    val text = input?.let(::responsesInputText).orEmpty().trim()
    require(text.isNotBlank() && text.length <= MAX_INPUT_CHARS) { "Input must contain 1-$MAX_INPUT_CHARS characters" }
    listOf(userInputItem(text))
}

/** Streams one answer to the phone and keeps it in the chat. Returns whether the model finished it. */
private suspend fun ApplicationCall.answer(user: AuthUser, chats: InferenceSessionRegistry, engine: EngineClient, sessionId: String, turn: JsonElement?): Boolean {
    val input = turnItems(turn)
    val (session, items) = chats.begin(user.userId, sessionId, input)
    try {
        val stream = openStream(engine, engineRequest(session, items)) ?: return false
        val events = EngineEvents("resp_" + UUID.randomUUID().toString().replace("-", ""), session.settings.contextTokens)
        stream.use {
            session.attach(it)
            relay(it, events)
        }
        if (events.completed) {
            chats.complete(session, input, events.output, events.usage)
            chats.rememberResponse(session, events.responseId)
        }
        return events.completed
    } finally {
        if (session.generating.get()) chats.finish(session)
    }
}

/** The engine's running answer, or null after telling the phone that there is none. */
private suspend fun ApplicationCall.openStream(engine: EngineClient, request: JsonObject): EngineStream? {
    val stream = try {
        withContext(Dispatchers.IO) { engine.open(request.toString(), requestId) }
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        application.log.warn("Inference upstream could not be reached: {}: {}", failure.javaClass.simpleName, failure.message)
        respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UNAVAILABLE", "The private model is not reachable. Try again shortly."))
        return null
    }
    if (stream.statusCode in 200..299) return stream
    val problem = withContext(Dispatchers.IO) { stream.use { it.body.bufferedReader().readText().take(1_000) } }
    application.log.warn("Inference upstream returned {}: {}", stream.statusCode, problem)
    respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UPSTREAM_ERROR", "The private model could not start this response"))
    return null
}

private suspend fun ApplicationCall.relay(stream: EngineStream, events: EngineEvents) = respondTextWriter(ContentType.Text.EventStream) {
    coroutineScope {
        val lines = Channel<String>(64)
        val reader = launch(Dispatchers.IO) {
            runCatching { stream.body.bufferedReader().use { text -> while (true) lines.send(text.readLine() ?: break) } }
                .onSuccess { lines.close() }.onFailure(lines::close)
        }
        while (true) {
            // A stalled model would block the reader forever; closing the stream ends the read.
            val next = withTimeoutOrNull(UPSTREAM_IDLE_MILLIS) { lines.receiveCatching() }
            if (next == null) {
                stream.close()
                write("event: error\ndata: {\"type\":\"error\",\"code\":\"INFERENCE_STALLED\"}\n\n")
                flush()
                break
            }
            val line = next.getOrNull() ?: break
            events.forward(line)?.let { write(it); write("\n") }
            if (line.isEmpty()) flush()
        }
        reader.cancelAndJoin()
    }
}
