package com.venusta.app

import android.net.Uri
import com.venusta.app.sync.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where a chat runs (ADR 0013): Nimbus AI on this phone or the private server. Both speak the OpenAI Responses
 * API, so only the address, the token and the labels differ.
 */
internal class ResponsesEndpoint(
    val credentials: RemoteCredentials,
    /** The backend label for telemetry when the engine does not report its own. */
    val label: String,
    /** The model name for telemetry; null shows the model id the engine reports. */
    val modelName: String?,
    /** Reads an attached image as a data URL; null when the endpoint takes text only. */
    val imageDataUrl: (suspend (Uri) -> String)? = null,
    /**
     * Starts an endpoint that refused the connection, such as Nimbus AI after an update or a restart, or wakes
     * one that Android has frozen; null when the app cannot do either.
     */
    val wake: (suspend () -> Unit)? = null,
    /**
     * A quick question before each request that times out when the endpoint's app is frozen. A frozen app's port
     * still accepts connections, so without this the request would wait for its whole read timeout.
     */
    val probe: (suspend () -> Unit)? = null,
    /** A request that has been silent this long is checked with [probe]. */
    val quietMillis: Long = 4_000,
    /** Nanoseconds that keep counting while Android has stopped the app. */
    val clock: () -> Long = System::nanoTime
)

/**
 * The whole chat as Venusta keeps it, as Responses input items: user messages, replies, tool calls and tool
 * results. It outlives any engine's chat, so a switch between this phone and the server, or a chat the engine
 * closed, opens the new chat with the same conversation. Photos are kept as their text only. Past
 * [maxCharacters], the oldest exchanges drop first; the engines trim further to fit their own context.
 */
class ChatTranscript(private val maxCharacters: Int = DEFAULT_MAX_CHARACTERS) {
    private val items = mutableListOf<JSONObject>()

    @Synchronized fun isEmpty(): Boolean = items.isEmpty()

    @Synchronized fun clear() = items.clear()

    /** Adds one finished request: its [input] and the reply's [output] items, or the [streamed] text when it has none. */
    @Synchronized fun record(input: JSONArray, output: JSONArray?, streamed: String) {
        for (index in 0 until input.length()) input.optJSONObject(index)?.let(::inputItem)?.let(items::add)
        val replies = (0 until (output?.length() ?: 0)).mapNotNull { output?.optJSONObject(it)?.let(::outputItem) }
        items += replies.ifEmpty { listOfNotNull(streamed.takeIf { it.isNotBlank() }?.let(::assistantMessage)) }
        while (items.size > 1 && items.sumOf { it.toString().length } > maxCharacters) dropOldestExchange()
    }

    /**
     * The items an opening request carries, without a tool call whose result never came. When they pass [maxCharacters],
     * the oldest look-ups go first, because the replies already say what they found, and then the oldest exchanges.
     * The transcript itself keeps everything, so an engine with more room still gets the whole chat.
     */
    @Synchronized fun forOpening(maxCharacters: Int = Int.MAX_VALUE): List<JSONObject> {
        val answered = items.filter { it.optString("type") == "function_call_output" }.map { it.optString("call_id") }.toSet()
        val exchanges = mutableListOf<MutableList<JSONObject>>()
        items.filterNot { it.optString("type") == "function_call" && it.optString("call_id") !in answered }.forEach { item ->
            if (exchanges.isEmpty() || item.isUserMessage()) exchanges += mutableListOf<JSONObject>()
            exchanges.last() += item
        }
        fun tooLong() = exchanges.sumOf { exchange -> exchange.sumOf { it.toString().length } } > maxCharacters
        for (exchange in exchanges) {
            if (!tooLong()) break
            exchange.removeAll { it.optString("type").startsWith("function_call") }
        }
        while (exchanges.isNotEmpty() && tooLong()) exchanges.removeAt(0)
        return exchanges.flatten().map { JSONObject(it.toString()) }
    }

    /** An exchange starts at a user message; its replies and tool turns go with it. */
    private fun dropOldestExchange() {
        items.removeAt(0)
        while (items.isNotEmpty() && !items.first().isUserMessage()) items.removeAt(0)
    }

    private fun JSONObject.isUserMessage() = optString("type", "message") == "message" && optString("role") == "user"

    private fun inputItem(item: JSONObject): JSONObject? = when (item.optString("type", "message")) {
        "function_call_output" -> JSONObject().put("type", "function_call_output").put("call_id", item.optString("call_id")).put("output", item.optString("output"))
        "message" -> {
            val text = textParts(item.opt("content"), "input_text")
            JSONObject().put("role", item.optString("role", "user"))
                .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text.ifBlank { "(photo)" })))
        }
        else -> null
    }

    private fun outputItem(item: JSONObject): JSONObject? = when (item.optString("type")) {
        "function_call" -> JSONObject().put("type", "function_call").put("call_id", item.optString("call_id"))
            .put("name", item.optString("name")).put("arguments", item.optString("arguments"))
        "message" -> textParts(item.opt("content"), "output_text").takeIf { it.isNotBlank() }?.let(::assistantMessage)
        else -> null
    }

    private fun assistantMessage(text: String) = JSONObject().put("type", "message").put("role", "assistant")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))

    private fun textParts(content: Any?, type: String): String = when (content) {
        is String -> content
        is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it) }
            .filter { it.optString("type") == type }.joinToString("\n") { it.optString("text") }
        else -> ""
    }

    companion object {
        /** About 12,000 tokens: room for a long chat, and small enough for the server's request limit. */
        const val DEFAULT_MAX_CHARACTERS = 48_000
    }
}

/**
 * One chat on a Responses endpoint. The first request opens it with the instructions, the tools, the ledger
 * overview and the [ChatTranscript] so far; each later request names the previous response, so the engine keeps
 * the chat and only new input is sent. If the engine has closed the chat, it is opened again from the transcript.
 */
internal class ResponsesSession(
    private val endpoint: ResponsesEndpoint,
    private val config: AiRuntimeSessionConfig
) : AiInferenceSession {
    override val sessionId: String = config.sessionId
    @Volatile private var closed = false
    @Volatile private var activeConnection: HttpURLConnection? = null
    /** The newest response; the next request continues from it. Null until the first reply. */
    @Volatile private var previousResponseId: String? = null
    @Volatile override var contextLimit: Int = config.contextTokens ?: 0
        private set
    private val nativeTools = config.tools != null
    private var lastInputWasToolResult = false
    /** Whether the last reply asked for a tool as JSON text. The engine made no call then, so it has none to match a result to. */
    private var toolCallWasText = false
    /** When the running request last received anything. */
    @Volatile private var lastHeardAt = 0L
    /** Whether the running request has shown any text, which a second request would show twice. */
    @Volatile private var textArrived = false
    private val transcript = config.transcript ?: ChatTranscript()

    override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit): AiInferenceResponse {
        val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", prompt))
        if (attachmentUri != null) {
            val reader = endpoint.imageDataUrl ?: error("This assistant reads text only")
            content.put(JSONObject().put("type", "input_image").put("image_url", reader(attachmentUri)))
        }
        lastInputWasToolResult = false
        return send(JSONArray().put(JSONObject().put("role", "user").put("content", content)), onDelta)
    }

    override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit): AiInferenceResponse {
        check(nativeTools) { "Tool results need a chat opened with tools" }
        lastInputWasToolResult = true
        if (toolCallWasText) {
            val result = JSONObject().put("tool_call_id", toolCallId).put("tool_result", resultJson).toString()
            return send(JSONArray().put(JSONObject().put("role", "user").put("content",
                JSONArray().put(JSONObject().put("type", "input_text").put("text", result)))), onDelta)
        }
        return send(JSONArray().put(JSONObject().put("type", "function_call_output").put("call_id", toolCallId).put("output", resultJson)), onDelta)
    }

    private suspend fun send(input: JSONArray, onDelta: (String) -> Unit): AiInferenceResponse = try {
        wakeIfFrozen()
        sendAwake(input, onDelta)
    } catch (failure: ApiException) {
        // A restart, an expiry or a new server model closed the chat. Nothing streamed yet, so open it again from the transcript.
        if (failure.statusCode != 404 || previousResponseId == null) throw failure
        previousResponseId = null
        sendAwake(input, onDelta)
    } catch (refused: java.net.ConnectException) {
        // The endpoint stopped, as Nimbus AI does when it is updated or restarted, and its chats went with it.
        // Nothing was sent, so start it and open the chat again from the transcript, once.
        val wake = endpoint.wake ?: throw refused
        wake()
        previousResponseId = null
        sendAwake(input, onDelta)
    } catch (cut: java.io.IOException) {
        // The phone closed Nimbus AI while it worked, as it does when memory runs short. No text arrived, so start
        // it and ask again, once. An endpoint that still listens failed for another reason.
        currentCoroutineContext().ensureActive()
        val wake = endpoint.wake
        if (wake == null || closed || textArrived || !endpointIsGone()) throw cut
        wake()
        previousResponseId = null
        sendAwake(input, onDelta)
    }

    /** Whether nothing listens at the endpoint's address any more. */
    private suspend fun endpointIsGone(): Boolean = withContext(Dispatchers.IO) {
        val url = URL(endpoint.credentials.baseUrl)
        try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(url.host, if (url.port > 0) url.port else url.defaultPort), 1_000) }
            false
        } catch (_: java.net.ConnectException) {
            true
        } catch (_: java.io.IOException) {
            false
        }
    }

    /** A frozen app keeps its chats, so the request continues the same chat after the wake. */
    private suspend fun wakeIfFrozen() {
        val probe = endpoint.probe ?: return
        try {
            probe()
        } catch (frozen: java.net.SocketTimeoutException) {
            endpoint.wake?.invoke()
        } catch (answered: ApiException) {
            // It is awake; the request itself reports what is wrong.
        }
    }

    /**
     * Android can freeze the endpoint's app at any moment, also just after it was woken or while it writes. Its
     * connection stays open then and says nothing, so a silent request asks the endpoint again until it is done.
     */
    private suspend fun sendAwake(input: JSONArray, onDelta: (String) -> Unit): AiInferenceResponse {
        if (endpoint.probe == null || endpoint.wake == null) return sendOnce(input, onDelta)
        return coroutineScope {
            val sentAt = endpoint.clock()
            lastHeardAt = sentAt
            var paused = false
            val watch = launch(Dispatchers.Default) {
                while (true) {
                    val waitingSince = endpoint.clock()
                    delay(endpoint.quietMillis)
                    // A pause this long means Android stopped Venusta too, as it does when the phone locks.
                    if (endpoint.clock() - waitingSince > (endpoint.quietMillis + PAUSE_MILLIS) * 1_000_000) paused = true
                    if (endpoint.clock() - lastHeardAt < endpoint.quietMillis * 1_000_000) continue
                    // A failed check or wake must not end a request that may still be answered.
                    try {
                        wakeIfFrozen()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (gone: java.net.ConnectException) {
                        // Nothing listens any more: the app was closed. Some phones leave its connections open, and the
                        // request would wait for its whole read timeout, so end it here.
                        activeConnection?.disconnect()
                        break
                    } catch (_: Exception) { }
                }
            }
            try {
                sendOnce(input, onDelta)
            } catch (error: java.io.IOException) {
                // The request ran out of time while both apps stood still. Nothing arrived, so ask again, once.
                if (!paused || lastHeardAt != sentAt || error is java.net.ConnectException) throw error
                watch.cancel()
                wakeIfFrozen()
                previousResponseId = null
                sendOnce(input, onDelta)
            } finally { watch.cancel() }
        }
    }

    private suspend fun sendOnce(input: JSONArray, onDelta: (String) -> Unit): AiInferenceResponse = withContext(Dispatchers.IO) {
        check(!closed) { "The assistant chat is closed" }
        val earlier = if (previousResponseId == null) transcript.forOpening(config.carriedCharacters ?: Int.MAX_VALUE) else emptyList()
        val body = responsesRequestBody(config, previousResponseId, input, earlier).toString().encodeToByteArray()
        val startedAt = System.nanoTime()
        var firstTokenAt = 0L
        textArrived = false
        val accumulated = StringBuilder()
        var completed: JSONObject? = null
        var cancellation: DisposableHandle? = null
        // A 401 arrives before any text streams, so trying again with a renewed token is safe.
        val connection = endpoint.credentials.call { token -> openStream(token, body) { cancellation = it } }
        try {
            val data = StringBuilder()
            connection.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    lastHeardAt = endpoint.clock()
                    if (line.startsWith("data:")) data.append(line.substringAfter("data:").trim())
                    if (line.isEmpty() && data.isNotEmpty()) {
                        val payload = data.toString()
                        data.clear()
                        if (payload == "[DONE]") continue
                        val event = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                        when (event.optString("type")) {
                            "response.output_text.delta" -> {
                                val delta = event.optString("delta")
                                if (delta.isNotEmpty()) {
                                    if (firstTokenAt == 0L) firstTokenAt = System.nanoTime()
                                    accumulated.append(delta)
                                    textArrived = true
                                    onDelta(delta)
                                }
                            }
                            "response.completed" -> completed = event.optJSONObject("response")
                            "response.failed", "response.incomplete", "error" -> {
                                val message = event.optJSONObject("error")?.optString("message")
                                    ?: event.optJSONObject("response")?.optJSONObject("error")?.optString("message")
                                    ?: "The model could not complete the response"
                                error(message)
                            }
                        }
                    }
                }
            }
            val response = completed ?: throw java.io.IOException("The model stream ended before completion")
            response.optString("id").takeIf { it.isNotBlank() }?.let { previousResponseId = it }
            transcript.record(input, response.optJSONArray("output"), accumulated.toString())
            val telemetry = response.optJSONObject("venusta_telemetry") ?: response.optJSONObject("nimbus") ?: JSONObject()
            telemetry.optInt("context_limit").takeIf { it > 0 }?.let { contextLimit = it }
            val text = responseDirective(response, accumulated.toString(), nativeTools, lastInputWasToolResult)
            toolCallWasText = nativeTools && responsesFunctionCall(response) == null &&
                runCatching { AssistantDirectiveParser.parse(text) }.getOrNull() is AssistantModelDirective.ToolCall
            val usage = response.optJSONObject("usage") ?: JSONObject()
            val inputTokens = usage.optInt("input_tokens")
            val outputTokens = usage.optInt("output_tokens")
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            val generationMs = telemetry.optLong("generation_milliseconds", telemetry.optLong("generation_ms", elapsedMs))
            val queueMs = telemetry.optLong("queue_milliseconds")
            AiInferenceResponse(
                text = text,
                usage = AiInferenceUsage(
                    modelId = response.optString("model", config.modelId.orEmpty()),
                    modelName = endpoint.modelName ?: telemetry.optString("model_name").ifBlank { readableModelName(response.optString("model")) },
                    backend = telemetry.optString("backend").takeIf { it.isNotBlank() }?.let { "${endpoint.label} · $it" } ?: endpoint.label,
                    promptTokens = inputTokens,
                    cachedPromptTokens = usage.optJSONObject("input_tokens_details")?.optInt("cached_tokens") ?: 0,
                    outputTokens = outputTokens,
                    totalTokens = usage.optInt("total_tokens", inputTokens + outputTokens),
                    estimatedContextTokens = telemetry.optInt("context_tokens").takeIf { it > 0 } ?: (inputTokens + outputTokens),
                    contextLimit = contextLimit,
                    generationMilliseconds = generationMs,
                    timeToFirstTokenMilliseconds = telemetry.optLong(
                        "time_to_first_token_milliseconds",
                        if (firstTokenAt > 0L) (firstTokenAt - startedAt) / 1_000_000L else 0L
                    ),
                    queueMilliseconds = queueMs,
                    networkMilliseconds = (elapsedMs - generationMs - queueMs).coerceAtLeast(0),
                    tokensPerSecond = telemetry.optDouble("tokens_per_second", if (generationMs > 0L) outputTokens * 1_000.0 / generationMs else 0.0)
                )
            )
        } finally {
            cancellation?.dispose()
            activeConnection = null
            connection.disconnect()
        }
    }

    /** Opens the response stream and waits for its status; an error status is thrown as [ApiException]. */
    private suspend fun openStream(token: String, bytes: ByteArray, onCancellation: (DisposableHandle) -> Unit): HttpURLConnection {
        val connection = (URL(endpoint.credentials.baseUrl + "/v1/responses").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = 3_000
            readTimeout = 180_000
            // Errors come back as JSON; without it the server can only answer 406 Not Acceptable.
            setRequestProperty("Accept", "text/event-stream, application/json")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
            doOutput = true
            setFixedLengthStreamingMode(bytes.size)
            outputStream.use { it.write(bytes) }
        }
        activeConnection = connection
        // Stop waiting as soon as the user cancels.
        val cancellation = currentCoroutineContext().job.invokeOnCompletion { connection.disconnect() }
        val status = try {
            connection.responseCode
        } catch (error: Throwable) {
            cancellation.dispose(); connection.disconnect(); throw error
        }
        if (status !in 200..299) {
            val raw = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            cancellation.dispose(); connection.disconnect()
            throw ApiException(status, remoteError(raw, status))
        }
        onCancellation(cancellation)
        return connection
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        activeConnection?.disconnect()
        val last = previousResponseId ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                remoteJsonRequest("DELETE", "/v1/responses/$last", endpoint.credentials.baseUrl, endpoint.credentials.accessToken, null, 2_000, 3_000)
            }
        }
    }
}

/**
 * One Responses request. The first opens the chat: the instructions, the tools, the ledger overview as the first
 * message, then the [earlier] chat from the transcript. Later requests carry only the new input and the id of the
 * previous response.
 */
internal fun responsesRequestBody(config: AiRuntimeSessionConfig, previousResponseId: String?, input: JSONArray, earlier: List<JSONObject> = emptyList()): JSONObject {
    val body = JSONObject().put("stream", true).put("store", false)
    if (previousResponseId != null) return body.put("previous_response_id", previousResponseId).put("input", input)
    val opening = JSONArray()
    config.contextMessage?.takeIf { it.isNotBlank() }?.let { context ->
        opening.put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", context))))
    }
    earlier.forEach(opening::put)
    for (index in 0 until input.length()) opening.put(input.get(index))
    return body
        .put("instructions", config.systemPrompt)
        .put("input", opening)
        .apply {
            config.modelId?.let { put("model", it) }
            config.maxOutputTokens?.let { put("max_output_tokens", it) }
            config.tools?.let { put("tools", JSONArray(it)) }
            config.responseSchema?.let { schema ->
                put("text", JSONObject().put("format", JSONObject().put("type", "json_schema").put("name", "reply").put("schema", JSONObject(schema))))
            }
        }
}

/**
 * A finished response as the text the app reads. With tools, a native tool call becomes the assistant's tool_call
 * directive and text becomes a final or clarification directive, so the turn runner reads one shape.
 */
internal fun responseDirective(response: JSONObject, streamed: String, nativeTools: Boolean, afterToolResult: Boolean): String {
    if (nativeTools) responsesFunctionCall(response)?.let { return it }
    val text = streamed.ifBlank { responsesOutputText(response) }
    if (text.isBlank()) {
        // After a tool result an empty reply is the model ending its turn: the tool already did the work.
        // Cards from the tool are the result, and their turn does not show this text.
        if (nativeTools && afterToolResult) return nativeTextDirective("I have nothing to add.")
        error("The model returned an empty response")
    }
    return if (nativeTools) nativeTextDirective(text) else text
}

/**
 * A model id as people read it, for an engine that reports only the id:
 * "gemma-4-e4b-it" becomes "Gemma 4 E4B". The "-it" (instruction-tuned) suffix is dropped.
 */
internal fun readableModelName(id: String): String =
    id.trim().removeSuffix("-it").split('-', '_').filter { it.isNotBlank() }.mapIndexed { index, part ->
        when {
            part.any(Char::isDigit) -> part.uppercase()
            index == 0 -> part.replaceFirstChar(Char::uppercase)
            else -> part
        }
    }.joinToString(" ")

/** A wait that runs over by this much was not a wait: the app was stopped. */
private const val PAUSE_MILLIS = 5_000L
