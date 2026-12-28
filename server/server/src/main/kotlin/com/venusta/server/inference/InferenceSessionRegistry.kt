package com.venusta.server.inference

import com.venusta.server.http.asUuid
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonElement

/** The open chats. Each belongs to one user, answers one request at a time and closes after [idleTtlMillis] without use. */
internal class InferenceSessionRegistry(
    private val idleTtlMillis: Long,
    private val maxSessionsPerUser: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private class Counters { val input = AtomicLong(); val cachedInput = AtomicLong(); val output = AtomicLong() }

    private val sessions = ConcurrentHashMap<String, InferenceSession>()
    private val countersByOwner = ConcurrentHashMap<UUID, Counters>()
    /** Newest response id to session id, for the standard `previous_response_id`. */
    private val responseSessions = ConcurrentHashMap<String, String>()

    /** Points [session] at its newest response; its older response ids stop working. */
    fun rememberResponse(session: InferenceSession, responseId: String) {
        synchronized(session) {
            session.latestResponseId?.let(responseSessions::remove)
            session.latestResponseId = responseId
        }
        responseSessions[responseId] = session.id
    }

    /** The session a response id continues, when it is the session's newest response and belongs to [ownerUserId]. */
    fun sessionForResponse(ownerUserId: UUID, responseId: String): String? =
        responseSessions[responseId]?.takeIf { id -> sessions[id]?.let { it.ownerUserId == ownerUserId && it.latestResponseId == responseId } == true }

    fun open(ownerUserId: UUID, request: InferenceSessionOpenRequest, settings: EngineSettings): InferenceSession {
        closeExpired()
        request.sessionId.asUuid("sessionId")
        require(request.systemPrompt.isNotBlank() && request.systemPrompt.length <= MAX_SESSION_PROMPT_CHARS) {
            "System prompt must contain 1-$MAX_SESSION_PROMPT_CHARS characters"
        }
        val tools = request.tools?.takeIf { it.isNotBlank() }?.let(::parseSessionTools)
        val responseSchema = request.responseSchema?.takeIf { request.responseFormat && tools == null }?.let(::parseResponseSchema)
        val contextItem = request.contextMessage?.takeIf { it.isNotBlank() }?.let { text ->
            require(text.length <= MAX_INPUT_CHARS) { "The context message must be at most $MAX_INPUT_CHARS characters" }
            userInputItem(text)
        }
        val fixedCharacters = request.systemPrompt.length + (tools?.toString()?.length ?: 0) + (contextItem?.toString()?.length ?: 0)
        require(fixedCharacters <= settings.promptTokens * INITIAL_CHARACTERS_PER_TOKEN) {
            "The system prompt, tools and context message are too large for the selected context and output limits"
        }
        val existing = sessions[request.sessionId]
        require(existing == null || existing.ownerUserId == ownerUserId) { "Session belongs to another user" }
        require(existing?.generating?.get() != true) { "Session is currently generating" }
        makeRoom(ownerUserId, request.sessionId)
        existing?.let(::end)
        return InferenceSession(
            request.sessionId, ownerUserId, request.systemPrompt, settings, request.responseFormat, responseSchema, tools, request.parallelToolCalls,
            ChatHistory(settings.promptTokens, fixedCharacters, contextItem), nowMillis()
        ).also { sessions[it.id] = it }
    }

    /** Starts one answer in a chat. Returns the chat and everything to send to the engine. */
    fun begin(ownerUserId: UUID, sessionId: String, input: List<JsonElement>): Pair<InferenceSession, List<JsonElement>> {
        closeExpired()
        val session = owned(ownerUserId, sessionId) ?: throw IllegalArgumentException("Inference session is missing or expired")
        require(session.tools != null || input.none(::isToolOutputItem)) { "Tool results need a session opened with tools" }
        require(input.sumOf { it.toString().length } <= session.history.roomCharacters()) { "Input is too large for the remaining session context" }
        require(session.generating.compareAndSet(false, true)) { "Only one response may run in a session at a time" }
        session.lastAccessMillis = nowMillis()
        return session to synchronized(session) { session.history.itemsWith(input) }
    }

    fun complete(session: InferenceSession, input: List<JsonElement>, output: List<JsonElement>, usage: InferenceUsage) {
        synchronized(session) { session.history.add(input, output, usage.inputTokens) }
        countersByOwner.computeIfAbsent(session.ownerUserId) { Counters() }.apply {
            this.input.addAndGet(usage.inputTokens)
            cachedInput.addAndGet(usage.cachedInputTokens)
            this.output.addAndGet(usage.outputTokens)
        }
        finish(session)
    }

    /** Ends an answer that gave no result; the chat stays as it was. */
    fun finish(session: InferenceSession) {
        session.detach()
        session.lastAccessMillis = nowMillis()
        session.generating.set(false)
    }

    fun cancel(ownerUserId: UUID, sessionId: String) { owned(ownerUserId, sessionId)?.stop() }

    fun close(ownerUserId: UUID, sessionId: String) { owned(ownerUserId, sessionId)?.let(::end) }

    fun closeAll() = sessions.values.toList().forEach(::end)

    fun status(ownerUserId: UUID, model: ModelState, contextLimit: Int): InferenceStatusResponse {
        val counters = countersByOwner[ownerUserId] ?: Counters()
        return InferenceStatusResponse(
            ready = model == ModelState.READY,
            loadFailed = model == ModelState.LOAD_FAILED,
            inputTokens = counters.input.get(),
            cachedInputTokens = counters.cachedInput.get(),
            outputTokens = counters.output.get(),
            totalTokens = counters.input.get() + counters.output.get(),
            contextTokens = sessions.values.filter { it.ownerUserId == ownerUserId }.maxOfOrNull { session -> synchronized(session) { session.history.usedTokens() } } ?: 0,
            contextLimit = contextLimit
        )
    }

    private fun owned(ownerUserId: UUID, sessionId: String): InferenceSession? = sessions[sessionId]?.also {
        require(it.ownerUserId == ownerUserId) { "Inference session belongs to another user" }
    }

    private fun end(session: InferenceSession) {
        if (!sessions.remove(session.id, session)) return
        synchronized(session) {
            session.latestResponseId?.let(responseSessions::remove)
            session.history.clear()
        }
        session.stop()
    }

    /**
     * Closes the user's longest unused sessions until one more fits. A phone that stops the app never closes its
     * session, so a refusal here would lock the user out until the idle time ends. The app keeps the whole chat and
     * opens it again (ADR 0014). A session that is answering is never closed.
     */
    private fun makeRoom(ownerUserId: UUID, openingId: String) {
        fun owned() = sessions.values.filter { it.ownerUserId == ownerUserId && it.id != openingId }
        for (oldest in owned().sortedBy { it.lastAccessMillis }) {
            if (owned().size < maxSessionsPerUser) return
            // Claims the session, so no answer can start in it while it closes.
            if (oldest.generating.compareAndSet(false, true)) end(oldest)
        }
        require(owned().size < maxSessionsPerUser) { "Wait for a running answer to finish before opening another chat" }
    }

    private fun closeExpired() {
        val cutoff = nowMillis() - idleTtlMillis
        sessions.values.filter { it.lastAccessMillis < cutoff && !it.generating.get() }.forEach(::end)
    }
}

private const val MAX_SESSION_PROMPT_CHARS = 32_000
