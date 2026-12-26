package com.venusta.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.InputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private val inferenceJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
// An opening request may carry the whole chat the app kept (ADR 0014), so it is larger than one turn.
private const val MAX_INFERENCE_REQUEST_BYTES = 256 * 1024
private const val UPSTREAM_IDLE_MILLIS = 120_000L
private const val MAX_SESSION_PROMPT_CHARS = 32_000
private const val MAX_INPUT_CHARS = 20_000
private const val MAX_RESPONSE_SCHEMA_CHARS = 32_000
private const val MAX_TOOLS_CHARS = 32_000
private const val MAX_TOOLS = 32
private val TOOL_NAME = Regex("^[A-Za-z0-9_]{1,64}$")

@Serializable
internal data class InferenceSessionOpenRequest(
    val sessionId: String,
    val systemPrompt: String,
    val model: String = "gemma-4-e2b-it",
    val contextTokens: Int = 16_384,
    val maxOutputTokens: Int = 384,
    val temperature: Double = 0.0,
    val topK: Int = 1,
    val topP: Double = 1.0,
    val seed: Int = 0,
    val responseFormat: Boolean = true,
    /** The JSON schema of one reply, as text. The engine then writes only replies of that shape. */
    val responseSchema: String? = null,
    /**
     * ADR 0012: the chat's tools, as a JSON array of Responses function tools. They stay the same for the whole
     * session; the engine's chat template writes them after the system prompt, and replies are native tool calls or text.
     */
    val tools: String? = null,
    /** Background facts for the whole chat (the ledger overview), sent as the first user message and never trimmed. */
    val contextMessage: String? = null
)

@Serializable
internal data class InferenceSessionOpenResponse(
    val sessionId: String,
    val state: String,
    val contextLimit: Int
)

@Serializable
internal data class InferenceStatusResponse(
    val ready: Boolean,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val contextTokens: Int,
    val contextLimit: Int
)

internal data class InferenceUsage(
    val inputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
    val outputTokens: Long = 0,
    val totalTokens: Long = inputTokens + outputTokens
)

private data class InferenceUsageCounters(
    val requests: AtomicLong = AtomicLong(),
    val input: AtomicLong = AtomicLong(),
    val cachedInput: AtomicLong = AtomicLong(),
    val output: AtomicLong = AtomicLong()
)

internal data class InferenceSession(
    val id: String,
    val ownerUserId: UUID,
    val systemPrompt: String,
    val model: String,
    val contextTokens: Int,
    /** The answer's limit. Thinking has its own budget on top of it. */
    val maxOutputTokens: Int,
    val reasoningEffort: String,
    /** Thinking tokens for each reply; 0 with thinking off. Earlier thinking is never sent again. */
    val thinkingTokens: Int = 0,
    val temperature: Double,
    val topK: Int,
    val topP: Double,
    val seed: Int,
    val responseFormat: Boolean,
    /** Sent to the engine as a JSON schema; with none, the engine is only asked for a JSON object. */
    val responseSchema: JsonObject? = null,
    /** The chat's tools (ADR 0012); with tools, replies are native tool calls or text and no reply schema is sent. */
    val tools: JsonArray? = null,
    /** The first user message of every request: background facts that are never trimmed. */
    val contextItem: JsonElement? = null,
    val createdAtMillis: Long,
    var lastAccessMillis: Long,
    /** One entry per exchange: the input item, then every output item of that reply. Trimmed whole. */
    val history: MutableList<List<JsonElement>> = mutableListOf(),
    /** Exchanges removed to fit the context since the session opened; the model is told about them. */
    var droppedExchanges: Int = 0,
    /** The id of the newest response, which `previous_response_id` names to continue this chat. */
    var latestResponseId: String? = null,
    /**
     * Characters of prompt per engine token, measured from the engine's own count after each reply.
     * Numbers and JSON use about 2, so a fixed 4 would let the history pass the context.
     */
    @Volatile var charactersPerToken: Double = INITIAL_CHARACTERS_PER_TOKEN,
    val generating: AtomicBoolean = AtomicBoolean(false),
    var activeStream: Closeable? = null,
    /** The prompt part that every request repeats: the system prompt, the tools and the context message. */
    val fixedCharacters: Int = systemPrompt.length + (tools?.toString()?.length ?: 0) + (contextItem?.toString()?.length ?: 0)
)

internal class InferenceSessionRegistry(
    private val idleTtlMillis: Long,
    private val maxSessionsPerUser: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val sessions = ConcurrentHashMap<String, InferenceSession>()
    private val countersByOwner = ConcurrentHashMap<UUID, InferenceUsageCounters>()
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

    fun open(ownerUserId: UUID, request: InferenceSessionOpenRequest, configuredModel: String, runtime: InferenceRuntimeSettings = InferenceRuntimeSettings()): InferenceSession {
        cleanupExpired()
        UUID.fromString(request.sessionId)
        require(request.systemPrompt.isNotBlank() && request.systemPrompt.length <= MAX_SESSION_PROMPT_CHARS) {
            "System prompt must contain 1-$MAX_SESSION_PROMPT_CHARS characters"
        }
        // The private owner dashboard is the authority for model runtime controls.
        // Phone values are accepted for wire compatibility but cannot silently
        // reduce or alter the server profile.
        val contextTokens = runtime.contextTokens
        val maxOutputTokens = runtime.maxOutputTokens
        val thinkingTokens = if (runtime.reasoningEffort == "none") 0 else runtime.thinkingTokens
        require(contextTokens in 512..32_768) { "Context must be between 512 and 32768 tokens" }
        require(maxOutputTokens in 64..4_096) { "Output must be between 64 and 4096 tokens" }
        require(maxOutputTokens + thinkingTokens < contextTokens) { "The answer and thinking limits must be smaller than the context limit" }
        require(request.systemPrompt.length <= ((contextTokens - maxOutputTokens - thinkingTokens) * INITIAL_CHARACTERS_PER_TOKEN).toInt()) {
            "System prompt is too large for the selected context and output limits"
        }
        val tools = request.tools?.takeIf { it.isNotBlank() }?.let(::parseSessionTools)
        // With native tools the engine's tool-call format is the reply shape, so no reply schema is sent.
        val responseSchema = request.responseSchema?.takeIf { request.responseFormat && tools == null }?.let(::parseResponseSchema)
        val contextItem = request.contextMessage?.takeIf { it.isNotBlank() }?.let { text ->
            require(text.length <= MAX_INPUT_CHARS) { "The context message must be at most $MAX_INPUT_CHARS characters" }
            userInputItem(text)
        }
        require(request.systemPrompt.length + (tools?.toString()?.length ?: 0) + (contextItem?.toString()?.length ?: 0) <=
            ((contextTokens - maxOutputTokens - thinkingTokens) * INITIAL_CHARACTERS_PER_TOKEN).toInt()) {
            "The system prompt, tools and context message are too large for the selected context and output limits"
        }
        val existing = sessions[request.sessionId]
        require(existing == null || existing.ownerUserId == ownerUserId) { "Session belongs to another user" }
        require(existing?.generating?.get() != true) { "Session is currently generating" }
        makeRoom(ownerUserId, request.sessionId)
        existing?.activeStream?.close()
        return InferenceSession(
            id = request.sessionId,
            ownerUserId = ownerUserId,
            systemPrompt = request.systemPrompt,
            model = configuredModel,
            contextTokens = contextTokens,
            maxOutputTokens = maxOutputTokens,
            reasoningEffort = runtime.reasoningEffort,
            thinkingTokens = thinkingTokens,
            temperature = runtime.temperature,
            topK = runtime.topK,
            topP = runtime.topP,
            seed = runtime.seed,
            responseFormat = request.responseFormat,
            responseSchema = responseSchema,
            tools = tools,
            contextItem = contextItem,
            createdAtMillis = nowMillis(),
            lastAccessMillis = nowMillis()
        ).also { sessions[request.sessionId] = it }
    }

    fun begin(ownerUserId: UUID, sessionId: String, input: JsonElement): Pair<InferenceSession, List<JsonElement>> {
        cleanupExpired()
        val session = sessions[sessionId] ?: throw IllegalArgumentException("Inference session is missing or expired")
        require(session.ownerUserId == ownerUserId) { "Inference session belongs to another user" }
        require(session.tools != null || !isToolOutputItem(input)) { "Tool results need a session opened with tools" }
        require(input.toString().length <= availableHistoryCharacters(session)) { "Input is too large for the remaining session context" }
        require(session.generating.compareAndSet(false, true)) { "Only one response may run in a session at a time" }
        session.lastAccessMillis = nowMillis()
        return session to synchronized(session) { contextHistory(session, input) }
    }

    /** Puts a chat the app carried over (ADR 0014) into a new session, trimmed to fit like any history. */
    fun seed(session: InferenceSession, exchanges: List<List<JsonElement>>) {
        if (exchanges.isEmpty()) return
        synchronized(session) {
            session.history += exchanges
            trimHistory(session)
        }
    }

    fun attachStream(session: InferenceSession, stream: Closeable) {
        synchronized(session) { session.activeStream = stream }
    }

    fun complete(session: InferenceSession, input: JsonElement, output: List<JsonElement>, usage: InferenceUsage) {
        synchronized(session) {
            // The engine counted the prompt it was sent: the system prompt, the tools, the context message, the history and this input.
            if (usage.inputTokens > 0) {
                val promptCharacters = session.fixedCharacters + historyCharacters(session) + input.toString().length
                session.charactersPerToken = (promptCharacters.toDouble() / usage.inputTokens)
                    .coerceIn(MIN_CHARACTERS_PER_TOKEN, MAX_CHARACTERS_PER_TOKEN)
            }
            session.history += listOf(input) + output.map(::historyOutputItem)
            trimHistory(session)
            session.activeStream = null
            session.lastAccessMillis = nowMillis()
        }
        countersByOwner.computeIfAbsent(session.ownerUserId) { InferenceUsageCounters() }.apply {
            requests.incrementAndGet()
            this.input.addAndGet(usage.inputTokens)
            cachedInput.addAndGet(usage.cachedInputTokens)
            this.output.addAndGet(usage.outputTokens)
        }
        session.generating.set(false)
    }

    fun fail(session: InferenceSession) {
        synchronized(session) { session.activeStream = null; session.lastAccessMillis = nowMillis() }
        session.generating.set(false)
    }

    fun cancel(ownerUserId: UUID, sessionId: String): Boolean {
        val session = sessions[sessionId] ?: return false
        require(session.ownerUserId == ownerUserId) { "Inference session belongs to another user" }
        synchronized(session) { session.activeStream?.close(); session.activeStream = null }
        session.generating.set(false)
        return true
    }

    fun close(ownerUserId: UUID, sessionId: String): Boolean {
        val session = sessions[sessionId] ?: return false
        require(session.ownerUserId == ownerUserId) { "Inference session belongs to another user" }
        sessions.remove(sessionId, session)
        synchronized(session) {
            session.latestResponseId?.let(responseSessions::remove)
            session.activeStream?.close(); session.activeStream = null; session.history.clear(); session.droppedExchanges = 0
        }
        session.generating.set(false)
        return true
    }

    fun closeAll() {
        responseSessions.clear()
        sessions.values.toList().forEach { session ->
            sessions.remove(session.id, session)
            synchronized(session) {
                session.activeStream?.close()
                session.activeStream = null
                session.history.clear()
                session.droppedExchanges = 0
            }
            session.generating.set(false)
        }
    }

    fun status(ownerUserId: UUID, ready: Boolean, contextLimit: Int): InferenceStatusResponse {
        val counters = countersByOwner[ownerUserId] ?: InferenceUsageCounters()
        val ownerSessions = sessions.values.filter { it.ownerUserId == ownerUserId }
        return InferenceStatusResponse(
            ready = ready,
            inputTokens = counters.input.get(),
            cachedInputTokens = counters.cachedInput.get(),
            outputTokens = counters.output.get(),
            totalTokens = counters.input.get() + counters.output.get(),
            contextTokens = ownerSessions.maxOfOrNull { session ->
                synchronized(session) { ((session.fixedCharacters + historyCharacters(session)) / session.charactersPerToken).toInt() }
            } ?: 0,
            contextLimit = contextLimit
        )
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
            if (oldest.generating.compareAndSet(false, true)) close(ownerUserId, oldest.id)
        }
        require(owned().size < maxSessionsPerUser) { "Wait for a running answer to finish before opening another chat" }
    }

    private fun cleanupExpired() {
        val cutoff = nowMillis() - idleTtlMillis
        sessions.values.filter { it.lastAccessMillis < cutoff && !it.generating.get() }.forEach { session ->
            if (sessions.remove(session.id, session)) synchronized(session) {
                session.latestResponseId?.let(responseSessions::remove)
                session.history.clear(); session.droppedExchanges = 0
            }
        }
    }

    /**
     * Drops the oldest whole exchanges until the history fits the context, and keeps at most
     * [MAX_HISTORY_EXCHANGES]. An exchange is never split, so a reply never loses its request.
     */
    private fun trimHistory(session: InferenceSession) {
        val maximumCharacters = availableHistoryCharacters(session) - CONTEXT_NOTE_RESERVE_CHARS
        while (session.history.size > 1 && historyCharacters(session) > maximumCharacters) {
            session.history.removeAt(0)
            session.droppedExchanges++
        }
        while (session.history.size > MAX_HISTORY_EXCHANGES) {
            session.history.removeAt(0)
            session.droppedExchanges++
        }
        // A tool result must follow its tool call, so the history never starts with one.
        while (session.history.size > 1 && isToolOutputItem(session.history.first().first())) {
            session.history.removeAt(0)
            session.droppedExchanges++
        }
    }

    private fun historyCharacters(session: InferenceSession): Int = session.history.sumOf { exchange -> exchange.sumOf { it.toString().length } }

    /**
     * The history to send with [input]. When older exchanges were dropped, the first kept request
     * carries a note that says so, so the model does not treat the shortened chat as complete.
     * The note joins an existing user message: some chat templates refuse two user turns in a row.
     */
    private fun contextHistory(session: InferenceSession, input: JsonElement): List<JsonElement> {
        val items = listOfNotNull(session.contextItem) + session.history.flatten() + input
        if (session.droppedExchanges == 0) return items
        return listOf(withContextNote(items.first(), contextNote(session.droppedExchanges))) + items.drop(1)
    }

    /** Room for history and input: the context, less the answer and thinking reserve, in measured characters. */
    internal fun availableHistoryCharacters(session: InferenceSession): Int =
        ((session.contextTokens - session.maxOutputTokens - session.thinkingTokens) * session.charactersPerToken -
            session.fixedCharacters).toInt().coerceAtLeast(1_024)
}

internal class UpstreamStream(
    val statusCode: Int,
    val body: InputStream,
    val contentType: String?,
    private val onClose: () -> Unit = {}
) : Closeable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        try { body.close() } finally { if (closed.compareAndSet(false, true)) onClose() }
    }
}

internal class OpenAiResponsesUpstream(
    baseUrl: String,
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val baseUrl = baseUrl.trimEnd('/')
    private val openStreams = AtomicInteger(0)
    @Volatile private var lastUseAt = clock()
    @Volatile private var lastHealthAt = 0L
    @Volatile private var lastHealth = false

    fun ready(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastHealthAt < 1_500L) return lastHealth
        lastHealth = runCatching {
            val request = HttpRequest.newBuilder(URI.create("$baseUrl/health"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build()
            http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() in 200..299
        }.getOrDefault(false)
        lastHealthAt = now
        return lastHealth
    }

    fun models(reload: Boolean = false): List<InferenceAdminModel> {
        val suffix = if (reload) "/models?reload=1" else "/models"
        val response = request("GET", suffix)
        val root = inferenceJson.parseToJsonElement(response).jsonObject
        return root["data"]?.jsonArray?.mapNotNull { item ->
            val value = item.jsonObject
            val id = value["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            InferenceAdminModel(
                id = id,
                status = value["status"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: "unknown",
                source = value["source"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                removable = value["can_remove"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                inputModalities = value["architecture"]?.jsonObject?.get("input_modalities")?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: listOf("text")
            )
        }.orEmpty()
    }

    fun modelReady(model: String): Boolean = runCatching {
        models().any { it.id == model && it.status in setOf("loaded", "sleeping") }
    }.getOrDefault(false)

    fun loadIfNeeded(model: String, knownModels: List<InferenceAdminModel> = models()) {
        lastUseAt = clock()
        val selected = knownModels.firstOrNull { it.id == model } ?: throw IllegalArgumentException("Selected model is not installed")
        if (selected.status !in setOf("loading", "loaded", "sleeping", "downloading")) post("/models/load", """{"model":${jsonString(model)}}""")
    }

    /**
     * Stops every running model worker when nothing used the engine for [idleSeconds].
     * A stopped worker holds no GPU memory; the next request starts it again. Returns the models it stopped.
     */
    fun unloadIdle(idleSeconds: Int): List<String> {
        if (idleSeconds <= 0 || openStreams.get() > 0 || clock() - lastUseAt < idleSeconds * 1_000L) return emptyList()
        val running = models().filter { it.status in RUNNING_WORKER_STATES }.map { it.id }
        running.forEach(::unloadModel)
        return running
    }

    fun unloadModel(model: String) {
        post("/models/unload", """{"model":${jsonString(model)}}""")
    }

    fun downloadModel(model: String) {
        post("/models", """{"model":${jsonString(model)}}""")
    }

    fun removeModel(model: String) {
        request("DELETE", "/models?model=${URLEncoder.encode(model, StandardCharsets.UTF_8)}")
    }

    fun open(body: String, requestId: String = "none"): UpstreamStream {
        val request = HttpRequest.newBuilder(URI.create("$baseUrl/v1/responses"))
            .timeout(Duration.ofMinutes(3))
            // Issue #17: the inference log can be matched to the API request.
            .header(REQUEST_ID_HEADER, requestId)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        openStreams.incrementAndGet()
        lastUseAt = clock()
        val finished = { lastUseAt = clock(); openStreams.decrementAndGet(); Unit }
        // A pooled connection the engine has already closed fails at once. The engine keeps no state
        // between requests, so one retry on a fresh connection is safe.
        val response = try {
            try {
                http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            } catch (first: IOException) {
                http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            }
        } catch (failure: Throwable) {
            finished()
            throw failure
        }
        return UpstreamStream(response.statusCode(), response.body(), response.headers().firstValue("Content-Type").orElse(null), finished)
    }

    private fun post(path: String, body: String): String = request("POST", path, body)

    private fun request(method: String, path: String, body: String? = null): String {
        val builder = HttpRequest.newBuilder(URI.create("$baseUrl$path"))
            .timeout(Duration.ofSeconds(20))
            .header("Accept", "application/json")
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            val message = runCatching {
                inferenceJson.parseToJsonElement(response.body()).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            throw IllegalArgumentException(message ?: "Inference manager rejected the request")
        }
        return response.body()
    }

    private fun jsonString(value: String): String = buildJsonObject { put("value", value) }.toString()
        .removePrefix("{\"value\":")
        .removeSuffix("}")

    private companion object {
        val RUNNING_WORKER_STATES = setOf("loaded", "sleeping")
    }
}

internal fun Route.inferenceRoutes(
    config: ServerConfig,
    database: Database,
    limiter: AbuseLimiter,
    sessions: InferenceSessionRegistry,
    upstream: OpenAiResponsesUpstream,
    admin: InferenceAdminService
) {
    get("/v1/inference/status") {
        val auth = call.authenticate(database) ?: return@get
        // ADR 0011: server AI is for this server's own users.
        if (auth.guest) return@get call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
call.noStoreHeader()
        if (!call.enforceRateLimit(limiter, "inference-status", auth.sessionId.toString(), INFERENCE_POLICY)) return@get
        val runtime = admin.settings()
        val ready = withContext(Dispatchers.IO) { admin.activeModelReady() }
        // The app opens no session while the model is not ready, so the status check starts the load.
        // Without this, a model unloaded by another job would leave the assistant "preparing" for good.
        if (!ready) withContext(Dispatchers.IO) { runCatching { admin.requestActiveModelLoad() } }
        call.respond(sessions.status(auth.userId, ready, runtime.contextTokens))
    }

    post("/v1/inference/sessions") {
        val auth = call.authenticate(database) ?: return@post
        // ADR 0011: server AI is for this server's own users.
        if (auth.guest) return@post call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
call.noStoreHeader()
        if (!call.enforceRateLimit(limiter, "inference-open", auth.sessionId.toString(), INFERENCE_POLICY)) return@post
        if (!withContext(Dispatchers.IO) { admin.activeModelReady() }) {
            withContext(Dispatchers.IO) { runCatching { admin.requestActiveModelLoad() } }
            return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UNAVAILABLE", "The assistant is preparing. Try again shortly."))
        }
        val request = inferenceJson.decodeFromString<InferenceSessionOpenRequest>(call.receiveText())
        val session = sessions.open(auth.userId, request, admin.activeModel(), admin.settings())
        call.respond(HttpStatusCode.Created, InferenceSessionOpenResponse(session.id, "open", session.contextTokens))
    }

    post("/v1/inference/sessions/{sessionId}/cancel") {
        val auth = call.authenticate(database) ?: return@post
        // ADR 0011: server AI is for this server's own users.
        if (auth.guest) return@post call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
call.noStoreHeader()
        val sessionId = call.parameters["sessionId"].orEmpty()
        sessions.cancel(auth.userId, sessionId)
        call.respond(HttpStatusCode.Accepted, buildJsonObject { put("status", "cancelled") })
    }

    delete("/v1/inference/sessions/{sessionId}") {
        val auth = call.authenticate(database) ?: return@delete
        // ADR 0011: server AI is for this server's own users.
        if (auth.guest) return@delete call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
call.noStoreHeader()
        val sessionId = call.parameters["sessionId"].orEmpty()
        sessions.close(auth.userId, sessionId)
        call.respond(HttpStatusCode.NoContent)
    }

    delete("/v1/responses/{responseId}") {
        val auth = call.authenticate(database) ?: return@delete
        if (auth.guest) return@delete call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
        call.noStoreHeader()
        val responseId = call.parameters["responseId"].orEmpty()
        val sessionId = sessions.sessionForResponse(auth.userId, responseId)
            ?: return@delete call.respond(HttpStatusCode.NotFound, ApiError("RESPONSE_NOT_FOUND", "No open chat has that response id"))
        sessions.close(auth.userId, sessionId)
        call.respond(buildJsonObject { put("id", responseId); put("object", "response.deleted"); put("deleted", true) })
    }

    post("/v1/responses") {
        val auth = call.authenticate(database) ?: return@post
        // ADR 0011: server AI is for this server's own users.
        if (auth.guest) return@post call.respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server AI is not available to group guests"))
call.noStoreHeader()
        if (!call.enforceRateLimit(limiter, "inference-response", auth.sessionId.toString(), INFERENCE_POLICY)) return@post
        val raw = call.receiveText()
        if (raw.encodeToByteArray().size > MAX_INFERENCE_REQUEST_BYTES) {
            return@post call.respond(HttpStatusCode.PayloadTooLarge, ApiError("PAYLOAD_TOO_LARGE", "Responses requests are limited to 256 KB"))
        }
        val request = runCatching { inferenceJson.parseToJsonElement(raw).jsonObject }
            .getOrElse { throw IllegalArgumentException("Responses request must be a JSON object") }
        // ADR 0013: a chat is named by the X-Venusta-Session-Id header (older apps), by previous_response_id,
        // or opened by this request from its instructions, tools and earlier input messages.
        val headerSession = call.request.headers["X-Venusta-Session-Id"].orEmpty()
        val previousResponse = request["previous_response_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        var openedHere: String? = null
        var turnInput = request["input"]
        val sessionId = when {
            headerSession.isNotBlank() -> headerSession
            previousResponse != null -> sessions.sessionForResponse(auth.userId, previousResponse)
                ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("PREVIOUS_RESPONSE_NOT_FOUND", "previous_response_id is unknown, superseded or closed"))
            else -> {
                if (!withContext(Dispatchers.IO) { admin.activeModelReady() }) {
                    withContext(Dispatchers.IO) { runCatching { admin.requestActiveModelLoad() } }
                    return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UNAVAILABLE", "The assistant is preparing. Try again shortly."))
                }
                val opening = openingFromResponsesRequest(request)
                turnInput = opening.input
                val opened = sessions.open(auth.userId, opening.request, admin.activeModel(), admin.settings())
                sessions.seed(opened, opening.history)
                opened.id.also { openedHere = it }
            }
        }
        if (openedHere == null) require(request["tools"] == null || request["tools"] == JsonArray(emptyList())) {
            "Tools are fixed when a chat opens; send them only in its first request"
        }
        // A turn is the user's text, or the result of the model's native tool call (ADR 0012).
        val inputItem = toolOutputInput(turnInput) ?: run {
            val inputText = turnInput?.let(::responsesInputText).orEmpty().trim()
            require(inputText.isNotBlank() && inputText.length <= MAX_INPUT_CHARS) { "Input must contain 1-$MAX_INPUT_CHARS characters" }
            userInputItem(inputText)
        }
        val (session, combinedHistory) = try {
            sessions.begin(auth.userId, sessionId, inputItem)
        } catch (failure: Exception) {
            openedHere?.let { sessions.close(auth.userId, it) }
            throw failure
        }
        val responseId = "resp_" + UUID.randomUUID().toString().replace("-", "")
        val upstreamBody = buildUpstreamResponsesRequest(session, combinedHistory).toString()
        val stream = try {
            withContext(Dispatchers.IO) { upstream.open(upstreamBody, call.requestId) }
        } catch (failure: CancellationException) {
            sessions.fail(session)
            throw failure
        } catch (failure: Exception) {
            sessions.fail(session)
            environment.log.warn("Inference upstream could not be reached: {}: {}", failure.javaClass.simpleName, failure.message)
            return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UNAVAILABLE", "The private model is not reachable. Try again shortly."))
        }
        if (stream.statusCode !in 200..299) {
            val upstreamError = withContext(Dispatchers.IO) { stream.use { it.body.bufferedReader().readText().take(1_000) } }
            sessions.fail(session)
            environment.log.warn("Inference upstream returned {}: {}", stream.statusCode, upstreamError)
            return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("INFERENCE_UPSTREAM_ERROR", "The private model could not start this response"))
        }
        sessions.attachStream(session, stream)
        var outputItems: List<JsonElement> = emptyList()
        var usage = InferenceUsage()
        var completed = false
        try {
            call.respondTextWriter(ContentType.Text.EventStream) {
                coroutineScope {
                    val lines = Channel<String>(64)
                    val producer = launch(Dispatchers.IO) {
                        runCatching {
                            stream.body.bufferedReader().use { reader ->
                                while (true) lines.send(reader.readLine() ?: break)
                            }
                        }.onSuccess { lines.close() }.onFailure(lines::close)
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
                        var forwarded = line
                        var forwardLine = true
                        if (line.startsWith("data:")) {
                            val data = line.substringAfter("data:").trim()
                            if (data.isNotBlank() && data != "[DONE]") {
                                val event = runCatching { inferenceJson.parseToJsonElement(data).jsonObject }.getOrNull()
                                val type = event?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (type == "response.completed") {
                                    val response = event?.get("response")?.jsonObject
                                    outputItems = response?.get("output")?.jsonArray?.toList().orEmpty()
                                        .filterNot(::isReasoningOutputItem)
                                    usage = response?.get("usage")?.jsonObject?.let(::parseUsage) ?: InferenceUsage()
                                    val enhanced = response?.let {
                                        JsonObject(it.filterKeys { key -> key !in SERVER_DETAIL_FIELDS && key != "output" && key != "id" } +
                                            ("id" to JsonPrimitive(responseId)) +
                                            ("output" to JsonArray(outputItems)) + ("venusta_telemetry" to buildJsonObject {
                                            put("context_tokens", usage.inputTokens)
                                            put("context_limit", session.contextTokens)
                                        }))
                                    }
                                    if (enhanced != null) forwarded = "data: ${JsonObject(event.filterKeys { key -> key !in SERVER_DETAIL_FIELDS } + ("response" to enhanced))}"
                                    completed = true
                                } else if (event != null && isReasoningStreamEvent(type, event)) {
                                    // Internal reasoning is neither user output nor session history.
                                    // Dropping it also avoids needless private-link traffic.
                                    forwardLine = false
                                } else if (event != null) {
                                    val sanitizedResponse = event["response"]?.let { value ->
                                        (value as? JsonObject)?.let { JsonObject(it.filterKeys { key -> key !in SERVER_DETAIL_FIELDS }) } ?: value
                                    }
                                    val sanitized = JsonObject(event.filterKeys { key -> key !in SERVER_DETAIL_FIELDS } +
                                        if (sanitizedResponse != null) mapOf("response" to sanitizedResponse) else emptyMap())
                                    forwarded = "data: $sanitized"
                                }
                            }
                        }
                        if (forwardLine) {
                            write(forwarded)
                            write("\n")
                            if (line.isEmpty()) flush()
                        }
                    }
                    producer.cancelAndJoin()
                }
            }
            if (completed) {
                sessions.complete(session, inputItem, outputItems, usage)
                sessions.rememberResponse(session, responseId)
            } else {
                sessions.fail(session)
                openedHere?.let { sessions.close(auth.userId, it) }
            }
        } catch (failure: Throwable) {
            sessions.fail(session)
            throw failure
        } finally {
            stream.close()
        }
    }
}

internal const val MAX_HISTORY_EXCHANGES = 32
/** Before the first reply is measured; finance text with numbers measured about 1.9. */
internal const val INITIAL_CHARACTERS_PER_TOKEN = 2.0
internal const val MIN_CHARACTERS_PER_TOKEN = 1.0
internal const val MAX_CHARACTERS_PER_TOKEN = 4.0
internal const val THINKING_BUDGET_MESSAGE = "\n\nThe thinking budget is used up. I write the final answer now.\n"
internal const val CONTEXT_NOTE_RESERVE_CHARS = 400

internal fun contextNote(dropped: Int): String =
    "Context note: the $dropped oldest exchange(s) of this chat were removed to fit the model context. " +
        "Facts from them may be missing. Read the ledger with the tools, or ask the user, before you rely on them."

/** Puts [note] in front of a user message's content; any other item is returned unchanged. */
internal fun withContextNote(item: JsonElement, note: String): JsonElement {
    val message = item as? JsonObject ?: return item
    val content = message["content"] as? JsonArray ?: return item
    val part = buildJsonObject { put("type", "input_text"); put("text", note) }
    return JsonObject(message + ("content" to JsonArray(listOf(part) + content)))
}

private val SERVER_DETAIL_FIELDS = setOf("model", "system_fingerprint", "timings", "backend", "engine")

private fun isReasoningOutputItem(item: JsonElement): Boolean =
    (item as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == "reasoning"

private fun isReasoningStreamEvent(type: String, event: JsonObject): Boolean =
    type.startsWith("response.reasoning_") || event["item"]?.let(::isReasoningOutputItem) == true

/** A reply schema from the phone: one JSON object of at most [MAX_RESPONSE_SCHEMA_CHARS] characters. */
internal fun parseResponseSchema(text: String): JsonObject {
    require(text.length <= MAX_RESPONSE_SCHEMA_CHARS) { "The reply schema must be at most $MAX_RESPONSE_SCHEMA_CHARS characters" }
    return runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        ?: throw IllegalArgumentException("The reply schema must be one JSON object")
}

internal fun userInputItem(text: String): JsonObject = buildJsonObject {
    put("role", "user")
    put("content", buildJsonArray { add(buildJsonObject { put("type", "input_text"); put("text", text) }) })
}

internal fun isToolOutputItem(item: JsonElement): Boolean =
    (item as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == "function_call_output"

/**
 * The chat's tools from the phone: a JSON array of Responses function tools, each with a name, a description
 * and a parameters schema. Only these fields reach the engine.
 */
internal fun parseSessionTools(text: String): JsonArray {
    require(text.length <= MAX_TOOLS_CHARS) { "The tools must be at most $MAX_TOOLS_CHARS characters" }
    val array = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonArray
        ?: throw IllegalArgumentException("The tools must be one JSON array")
    require(array.size in 1..MAX_TOOLS) { "Send 1-$MAX_TOOLS tools" }
    val names = mutableSetOf<String>()
    return JsonArray(array.map { element ->
        val tool = element as? JsonObject ?: throw IllegalArgumentException("Each tool must be a JSON object")
        require(tool["type"]?.jsonPrimitive?.contentOrNull == "function") { "Each tool must have type function" }
        val name = tool["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(TOOL_NAME.matches(name) && names.add(name)) { "Each tool needs a unique name of letters, digits and _" }
        val parameters = tool["parameters"] as? JsonObject ?: throw IllegalArgumentException("Tool $name needs a parameters schema")
        buildJsonObject {
            put("type", "function")
            put("name", name)
            put("description", tool["description"]?.jsonPrimitive?.contentOrNull.orEmpty())
            put("parameters", parameters)
        }
    })
}

/** A turn that returns a tool's result: one function_call_output item with the call's id. */
internal fun toolOutputInput(input: JsonElement?): JsonObject? {
    val item = ((input as? JsonArray)?.singleOrNull() as? JsonObject)?.takeIf(::isToolOutputItem) ?: return null
    val callId = item["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val output = item["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
    require(callId.isNotBlank() && callId.length <= 128) { "A tool result needs the call_id of its tool call" }
    require(output.isNotBlank() && output.length <= MAX_INPUT_CHARS) { "A tool result must contain 1-$MAX_INPUT_CHARS characters" }
    return buildJsonObject { put("type", "function_call_output"); put("call_id", callId); put("output", output) }
}

/** A reply item as the history keeps it: a tool call keeps only what the engine needs to see it again. */
internal fun historyOutputItem(item: JsonElement): JsonElement {
    val objectItem = item as? JsonObject ?: return item
    if (objectItem["type"]?.jsonPrimitive?.contentOrNull != "function_call") return item
    return buildJsonObject {
        put("type", "function_call")
        objectItem["call_id"]?.let { put("call_id", it) }
        objectItem["name"]?.let { put("name", it) }
        objectItem["arguments"]?.let { put("arguments", it) }
    }
}

internal fun buildUpstreamResponsesRequest(session: InferenceSession, history: List<JsonElement>): JsonObject = buildJsonObject {
    put("model", session.model)
    put("instructions", session.systemPrompt)
    put("input", JsonArray(history))
    put("stream", true)
    put("store", false)
    put("cache_prompt", true)
    // The engine counts thinking as output, so the request limit is the answer plus the thinking budget.
    put("max_output_tokens", session.maxOutputTokens + session.thinkingTokens)
    if (session.reasoningEffort == "none") put("reasoning", buildJsonObject { put("effort", "none") })
    else {
        put("reasoning_budget_tokens", session.thinkingTokens)
        // Without this line, a model stopped mid-thought goes on thinking in the visible answer.
        put("reasoning_budget_message", THINKING_BUDGET_MESSAGE)
    }
    put("temperature", session.temperature)
    put("top_k", session.topK)
    put("top_p", session.topP)
    put("seed", session.seed)
    put("parallel_tool_calls", false)
    // llama.cpp's Responses endpoint ignores text.format; it reads the Chat Completions field response_format.
    if (session.tools != null) {
        put("tools", session.tools)
        put("tool_choice", "auto")
    }
    val schema = session.responseSchema
    if (session.tools == null && schema != null) put("response_format", buildJsonObject {
        put("type", "json_schema")
        put("json_schema", buildJsonObject {
            put("name", "reply")
            put("schema", schema)
            put("strict", true)
        })
    }) else if (session.tools == null && session.responseFormat) put("response_format", buildJsonObject { put("type", "json_object") })
    put("metadata", buildJsonObject { put("venusta_session_id", session.id) })
}

private fun responsesInputText(input: JsonElement): String = when (input) {
    is JsonPrimitive -> input.contentOrNull.orEmpty()
    is JsonArray -> input.joinToString("\n") { item ->
        val objectItem = item as? JsonObject ?: return@joinToString ""
        val content = objectItem["content"]
        when (content) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.joinToString("\n") { block ->
                (block as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            else -> objectItem["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }
    else -> ""
}

private fun parseUsage(value: JsonObject): InferenceUsage {
    val input = value["input_tokens"]?.jsonPrimitive?.longOrNull
        ?: value["prompt_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
    val output = value["output_tokens"]?.jsonPrimitive?.longOrNull
        ?: value["completion_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
    val cached = value["input_tokens_details"]?.jsonObject?.get("cached_tokens")?.jsonPrimitive?.longOrNull
        ?: value["prompt_tokens_details"]?.jsonObject?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L
    val total = value["total_tokens"]?.jsonPrimitive?.longOrNull ?: input + output
    return InferenceUsage(input, cached, output, total)
}

/**
 * ADR 0013: a chat opened by a standard Responses request. The instructions become the system prompt,
 * the tools stay for the whole chat, and user messages before the newest turn become the context message.
 * Returns the session request and the newest turn: the last user message or the final tool result.
 */
/** A chat opened by a Responses request: the session to open, earlier exchanges to seed, and this turn's input. */
internal class ResponsesOpening(val request: InferenceSessionOpenRequest, val history: List<List<JsonElement>>, val input: JsonElement)

/**
 * Opens a chat from a Responses request without `previous_response_id`. Leading user messages are the app's
 * background facts and become the context message. Any earlier chat after them (ADR 0014: the app keeps the chat
 * and carries it to a new engine) becomes history exchanges: each starts at a user message or a tool result.
 */
internal fun openingFromResponsesRequest(request: JsonObject): ResponsesOpening {
    val instructions = request["instructions"]?.jsonPrimitive?.contentOrNull.orEmpty()
    require(instructions.isNotBlank()) { "instructions are required to open a chat" }
    val items = when (val input = request["input"]) {
        is JsonArray -> input.toList()
        is JsonPrimitive -> listOf(userInputItem(input.contentOrNull.orEmpty()))
        else -> throw IllegalArgumentException("input is required")
    }
    require(items.isNotEmpty()) { "input is required" }
    val earlier = items.dropLast(1)
    // The background is the leading user messages, except one that a reply answers: that one opens the carried chat.
    val run = earlier.takeWhile(::isUserMessageItem)
    val answered = earlier.getOrNull(run.size)?.let { !isToolOutputItem(it) } == true
    val leading = if (answered) run.dropLast(1) else run
    val context = leading.joinToString("\n\n") { responsesInputText(JsonArray(listOf(it))) }.trim()
    val tools = (request["tools"] as? JsonArray)?.takeIf { it.isNotEmpty() }
    return ResponsesOpening(
        InferenceSessionOpenRequest(
            sessionId = UUID.randomUUID().toString(),
            systemPrompt = instructions,
            tools = tools?.toString(),
            contextMessage = context.ifBlank { null }
        ),
        carriedExchanges(earlier.drop(leading.size)),
        JsonArray(listOf(items.last()))
    )
}

/** Earlier chat items as exchanges, in the shape the session keeps. A reply or tool call joins the exchange before it. */
internal fun carriedExchanges(items: List<JsonElement>): List<List<JsonElement>> {
    val exchanges = mutableListOf<MutableList<JsonElement>>()
    items.forEach { item ->
        val objectItem = item as? JsonObject ?: throw IllegalArgumentException("Each input item must be an object")
        val type = objectItem["type"]?.jsonPrimitive?.contentOrNull ?: "message"
        val role = objectItem["role"]?.jsonPrimitive?.contentOrNull
        when {
            isUserMessageItem(item) -> exchanges += mutableListOf<JsonElement>(userInputItem(responsesInputText(JsonArray(listOf(item)))))
            type == "function_call_output" -> exchanges += mutableListOf<JsonElement>(item)
            type == "function_call" || (type == "message" && role == "assistant") ->
                exchanges.lastOrNull()?.add(historyOutputItem(item)) ?: throw IllegalArgumentException("A reply must follow a user message")
            else -> throw IllegalArgumentException("Input item type $type is not supported in an earlier chat")
        }
    }
    return exchanges
}

private fun isUserMessageItem(item: JsonElement): Boolean {
    val objectItem = item as? JsonObject ?: return false
    return (objectItem["type"]?.jsonPrimitive?.contentOrNull ?: "message") == "message" && objectItem["role"]?.jsonPrimitive?.contentOrNull == "user"
}
