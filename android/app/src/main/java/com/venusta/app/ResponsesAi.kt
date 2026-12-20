package com.venusta.app

import android.net.Uri
import com.venusta.app.sync.ApiException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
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
    val imageDataUrl: (suspend (Uri) -> String)? = null
)

/**
 * One chat on a Responses endpoint. The first request opens it with the instructions, the tools and the ledger
 * overview; each later request names the previous response, so the engine keeps the chat and only new input is sent.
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
    @Volatile private var contextLimit: Int = config.contextTokens ?: 0
    private val nativeTools = config.tools != null
    private var lastInputWasToolResult = false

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
        return send(JSONArray().put(JSONObject().put("type", "function_call_output").put("call_id", toolCallId).put("output", resultJson)), onDelta)
    }

    private suspend fun send(input: JSONArray, onDelta: (String) -> Unit): AiInferenceResponse = withContext(Dispatchers.IO) {
        check(!closed) { "The assistant chat is closed" }
        val body = responsesRequestBody(config, previousResponseId, input).toString().encodeToByteArray()
        val startedAt = System.nanoTime()
        var firstTokenAt = 0L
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
            val response = completed ?: error("The model stream ended before completion")
            response.optString("id").takeIf { it.isNotBlank() }?.let { previousResponseId = it }
            val telemetry = response.optJSONObject("venusta_telemetry") ?: response.optJSONObject("nimbus") ?: JSONObject()
            telemetry.optInt("context_limit").takeIf { it > 0 }?.let { contextLimit = it }
            val text = responseDirective(response, accumulated.toString(), nativeTools, lastInputWasToolResult)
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
                    modelName = endpoint.modelName ?: response.optString("model"),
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
 * One Responses request. The first opens the chat: the instructions, the tools, and the ledger overview as the
 * first message. Later requests carry only the new input and the id of the previous response.
 */
internal fun responsesRequestBody(config: AiRuntimeSessionConfig, previousResponseId: String?, input: JSONArray): JSONObject {
    val body = JSONObject().put("stream", true).put("store", false)
    if (previousResponseId != null) return body.put("previous_response_id", previousResponseId).put("input", input)
    val opening = JSONArray()
    config.contextMessage?.takeIf { it.isNotBlank() }?.let { context ->
        opening.put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", context))))
    }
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
