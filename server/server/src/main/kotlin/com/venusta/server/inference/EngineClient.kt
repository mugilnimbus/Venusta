package com.venusta.server.inference

import com.venusta.server.http.REQUEST_ID_HEADER
import io.ktor.server.routing.post
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** An answer that the engine is still writing. */
internal class EngineStream(
    val statusCode: Int,
    val body: InputStream,
    private val onClose: () -> Unit = {}
) : Closeable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        try { body.close() } finally { if (closed.compareAndSet(false, true)) onClose() }
    }
}

/** The llama.cpp container: its models, and one streamed answer at a time per chat. */
internal class EngineClient(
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

    fun models(reload: Boolean = false): List<EngineModel> {
        val suffix = if (reload) "/models?reload=1" else "/models"
        val response = request("GET", suffix)
        val root = Json.parseToJsonElement(response).jsonObject
        return root["data"]?.jsonArray?.mapNotNull { item ->
            val value = item.jsonObject
            val id = value["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val status = value["status"]?.jsonObject
            EngineModel(
                id = id,
                status = status?.get("value")?.jsonPrimitive?.contentOrNull ?: "unknown",
                loadFailed = status?.get("failed")?.jsonPrimitive?.booleanOrNull ?: false,
                source = value["source"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                removable = value["can_remove"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                inputModalities = value["architecture"]?.jsonObject?.get("input_modalities")?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: listOf("text")
            )
        }.orEmpty()
    }

    fun modelState(model: String): ModelState {
        val found = runCatching { models() }.getOrDefault(emptyList()).firstOrNull { it.id == model }
        return when {
            found == null -> ModelState.PREPARING
            found.status in setOf("loaded", "sleeping") -> ModelState.READY
            found.loadFailed -> ModelState.LOAD_FAILED
            else -> ModelState.PREPARING
        }
    }

    fun loadIfNeeded(model: String, knownModels: List<EngineModel> = models()) {
        lastUseAt = clock()
        val selected = knownModels.firstOrNull { it.id == model } ?: throw IllegalArgumentException("Selected model is not installed")
        if (selected.status !in setOf("loading", "loaded", "sleeping", "downloading")) post("/models/load", modelBody(model))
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
        post("/models/unload", modelBody(model))
    }

    fun downloadModel(model: String) {
        post("/models", modelBody(model))
    }

    fun removeModel(model: String) {
        request("DELETE", "/models?model=${URLEncoder.encode(model, StandardCharsets.UTF_8)}")
    }

    fun open(body: String, requestId: String = "none"): EngineStream {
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
        return EngineStream(response.statusCode(), response.body(), finished)
    }

    private fun modelBody(model: String) = buildJsonObject { put("model", model) }.toString()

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
                Json.parseToJsonElement(response.body()).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            throw IllegalArgumentException(message ?: "Inference manager rejected the request")
        }
        return response.body()
    }

    private companion object {
        val RUNNING_WORKER_STATES = setOf("loaded", "sleeping")
    }
}

@Serializable
internal data class EngineModel(
    val id: String,
    val status: String,
    val source: String,
    val removable: Boolean,
    val inputModalities: List<String> = listOf("text"),
    /** The last try to load it failed, for example because the graphics memory was full. A new try clears this. */
    val loadFailed: Boolean = false
)

/** Whether the model can answer now. */
internal enum class ModelState { READY, PREPARING, LOAD_FAILED }
