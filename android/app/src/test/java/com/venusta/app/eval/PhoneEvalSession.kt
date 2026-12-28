package com.venusta.app.eval

import android.net.Uri
import com.nimbus.ai.sdk.Availability
import com.nimbus.ai.sdk.EmbeddingInput
import com.nimbus.ai.sdk.Embeddings
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusClient
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.NimbusStatus
import com.nimbus.ai.sdk.Permission
import com.nimbus.ai.sdk.Priority
import com.nimbus.ai.sdk.Turn
import com.nimbus.ai.sdk.Usage
import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.ai.NimbusSession
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The chat session that the phone uses, with a model on this computer in place of Nimbus AI. So the eval also covers
 * what Venusta puts in the model's context, and when it takes old look-ups out.
 */
class PhoneEvalSession(baseUrl: String, model: String, config: AiRuntimeSessionConfig) : EvalSession {
    private val client = DesktopNimbusClient(baseUrl, model, config.contextTokens ?: 8_192)
    private val inner = NimbusSession(client, config, client.status) { error("This eval sends no pictures") }
    override val sessionId: String get() = inner.sessionId
    override val calls get() = client.calls
    override val promptTokens get() = client.promptTokens
    override val outputTokens get() = client.outputTokens
    override val milliseconds get() = client.milliseconds

    override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit): AiInferenceResponse =
        inner.sendUserMessageDetailed(prompt, attachmentUri, onDelta)
    override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit): AiInferenceResponse =
        inner.sendToolResultDetailed(toolCallId, resultJson, onDelta)
    override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit): AiInferenceResponse =
        inner.sendToolResultsDetailed(results, onDelta)
    override fun keepToolResults(results: List<Pair<String, String>>) = inner.keepToolResults(results)
    override suspend fun close() = inner.close()
    override fun resetCounters() = client.resetCounters()
}

/** Answers a [NimbusRequest] through an OpenAI-compatible chat API, such as LM Studio. */
private class DesktopNimbusClient(private val baseUrl: String, private val model: String, contextTokens: Int) : NimbusClient {
    val status = NimbusStatus("eval", ready = true, model, model, loaded = true, setOf("text"), contextTokens, embeddings = false, Permission.entries.toSet())
    var calls = 0; private set
    var promptTokens = 0; private set
    var outputTokens = 0; private set
    var milliseconds = 0L; private set

    fun resetCounters() { calls = 0; promptTokens = 0; outputTokens = 0; milliseconds = 0 }

    override suspend fun availability() = Availability.READY
    override suspend fun status() = status
    override suspend fun embed(inputs: List<EmbeddingInput>, dimensions: Int, priority: Priority): Embeddings = error("This eval needs no embeddings")
    override fun close() {}

    override fun respond(request: NimbusRequest): Flow<NimbusEvent> = flow {
        val body = JSONObject().put("model", model).put("messages", messages(request)).put("max_tokens", request.maxOutputTokens)
            .put("temperature", request.temperature).put("top_p", request.topP).put("top_k", request.topK).put("reasoning_effort", "none")
        if (request.tools.isNotEmpty()) body.put("tools", JSONArray(request.tools.map {
            JSONObject().put("type", "function").put("function", JSONObject().put("name", it.name).put("description", it.description).put("parameters", JSONObject(it.parametersJson)))
        }))
        val started = System.nanoTime()
        val reply = post(body)
        calls++
        milliseconds += (System.nanoTime() - started) / 1_000_000
        val usage = reply.getJSONObject("usage")
        promptTokens += usage.getInt("prompt_tokens")
        outputTokens += usage.getInt("completion_tokens")
        val choice = reply.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        emit(NimbusEvent.Started)
        message.optString("content").takeIf { it.isNotEmpty() && !message.isNull("content") }?.let { emit(NimbusEvent.TextDelta(it)) }
        val tools = message.optJSONArray("tool_calls") ?: JSONArray()
        for (index in 0 until tools.length()) tools.getJSONObject(index).let {
            emit(NimbusEvent.ToolCall(it.getString("id"), it.getJSONObject("function").getString("name"), it.getJSONObject("function").getString("arguments")))
        }
        emit(NimbusEvent.Completed(
            when { tools.length() > 0 -> FinishReason.TOOL_CALLS; choice.optString("finish_reason") == "length" -> FinishReason.LENGTH; else -> FinishReason.STOP },
            Usage(usage.getInt("prompt_tokens"), 0, usage.getInt("completion_tokens"), usage.getInt("total_tokens"), status.contextTokens), model, "desktop"
        ))
    }

    /** One assistant message holds all tool calls of a reply, as the chat API wants it. */
    private fun messages(request: NimbusRequest) = JSONArray().apply {
        request.instructions?.let { put(JSONObject().put("role", "system").put("content", it)) }
        var calls: JSONArray? = null
        request.conversation.forEach { turn ->
            if (turn is Turn.ToolCall) {
                val list = calls ?: JSONArray().also { calls = it; put(JSONObject().put("role", "assistant").put("content", "").put("tool_calls", it)) }
                list.put(JSONObject().put("id", turn.callId).put("type", "function").put("function", JSONObject().put("name", turn.name).put("arguments", turn.arguments)))
                return@forEach
            }
            calls = null
            put(when (turn) {
                is Turn.User -> JSONObject().put("role", "user").put("content", turn.text)
                is Turn.Assistant -> JSONObject().put("role", "assistant").put("content", turn.text)
                is Turn.ToolResult -> JSONObject().put("role", "tool").put("tool_call_id", turn.callId).put("content", turn.output)
                is Turn.ToolCall -> error("handled above")
            })
        }
    }

    private fun post(body: JSONObject): JSONObject {
        val connection = URI("$baseUrl/chat/completions").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 5_000
        connection.readTimeout = 240_000
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = (if (connection.responseCode < 400) connection.inputStream else connection.errorStream).bufferedReader().readText()
        check(connection.responseCode < 400) { "The model server answered ${connection.responseCode}: ${text.take(300)}" }
        return JSONObject(text)
    }
}
