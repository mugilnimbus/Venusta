package com.venusta.app.eval

import android.net.Uri
import com.venusta.app.AiInferenceResponse
import com.venusta.app.AiInferenceSession
import com.venusta.app.AiInferenceUsage
import com.venusta.app.AssistantToolSet
import com.venusta.app.FinanceAssistantTools
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * A model session over an OpenAI-compatible chat API (LM Studio, llama.cpp), for the desktop eval only.
 * Like the private-server session, a tool result goes back as a user turn:
 * {"tool_call_id":…,"tool_result":…}. The history is resent on every call and trimmed like the
 * server's (InferenceRoutes.kt): whole exchanges, oldest first, at most [MAX_EXCHANGES], and a note
 * in the first kept request says how many were dropped.
 */
class OpenAiChatSession(
    private val baseUrl: String,
    private val model: String,
    systemPrompt: String,
    private val maxOutputTokens: Int = 384,
    private val jsonMode: Boolean = true,
    /** Characters of history that fit the context; null keeps everything. */
    private val historyCharacters: Int? = null
) : EvalSession {
    override val sessionId: String = java.util.UUID.randomUUID().toString()
    private val system = JSONObject().put("role", "system").put("content", systemPrompt)
    /** One user message and the model's reply per model call. */
    private val exchanges = mutableListOf<List<JSONObject>>()
    override var droppedExchanges = 0
        private set
    override var calls = 0
        private set
    override var promptTokens = 0
        private set
    override var outputTokens = 0
        private set
    override var milliseconds = 0L
        private set

    override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit): AiInferenceResponse =
        complete(prompt)

    override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit): AiInferenceResponse {
        val result: Any = runCatching { JSONObject(resultJson) }.getOrElse { resultJson }
        return complete(JSONObject().put("tool_call_id", toolCallId).put("tool_result", result).toString())
    }

    override suspend fun close() {}

    /** Starts counting again, so earlier unscored turns do not count toward the scored one. */
    override fun resetCounters() { calls = 0; promptTokens = 0; outputTokens = 0; milliseconds = 0 }

    private fun messages(user: JSONObject): JSONArray {
        val items = exchanges.flatten() + user
        val first = items.first().let { item ->
            if (droppedExchanges == 0) item
            else JSONObject(item.toString()).put("content", contextNote(droppedExchanges) + "\n\n" + item.getString("content"))
        }
        return JSONArray().put(system).put(first).apply { items.drop(1).forEach { put(it) } }
    }

    private fun trim() {
        val budget = historyCharacters ?: return
        val maximum = budget - NOTE_RESERVE_CHARS
        while (exchanges.size > 1 && exchanges.sumOf { e -> e.sumOf { it.toString().length } } > maximum) { exchanges.removeAt(0); droppedExchanges++ }
        while (exchanges.size > MAX_EXCHANGES) { exchanges.removeAt(0); droppedExchanges++ }
    }

    companion object {
        // The same values and wording as the server (InferenceRoutes.kt).
        const val MAX_EXCHANGES = 32
        const val NOTE_RESERVE_CHARS = 400
        fun contextNote(dropped: Int) =
            "Context note: the $dropped oldest exchange(s) of this chat were removed to fit the model context. " +
                "Facts from them may be missing. Read the ledger with the tools, or ask the user, before you rely on them."
    }

    private fun complete(userText: String): AiInferenceResponse {
        val user = JSONObject().put("role", "user").put("content", userText)
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages(user))
            .put("temperature", 0.0)
            .put("top_k", 1)
            .put("top_p", 1.0)
            .put("seed", 0)
            .put("max_tokens", maxOutputTokens)
            .put("stream", false)
            // Thinking off, as on the phone and the server. llama.cpp reads chat_template_kwargs; LM Studio
            // ignores it and reads only reasoning_effort. With thinking on, the reasoning used the whole
            // output limit and the reply came back empty, which the eval counted as a JSON repair.
            .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            .put("reasoning_effort", "none")
        // The same reply schema as the app sends to the phone and the server.
        if (jsonMode) body.put("response_format", JSONObject().put("type", "json_schema").put("json_schema",
            JSONObject().put("name", "directive").put("schema", JSONObject(FinanceAssistantTools.replySchema(AssistantToolSet.FULL)))))
        val started = System.nanoTime()
        val connection = (URL("$baseUrl/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 600_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val status = connection.responseCode
        val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        check(status in 200..299) { "Model server returned $status: ${raw.take(300)}" }
        val reply = JSONObject(raw)
        val text = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        val usage = reply.optJSONObject("usage")
        val elapsed = (System.nanoTime() - started) / 1_000_000
        calls++
        promptTokens += usage?.optInt("prompt_tokens") ?: 0
        outputTokens += usage?.optInt("completion_tokens") ?: 0
        milliseconds += elapsed
        exchanges += listOf(user, JSONObject().put("role", "assistant").put("content", text))
        trim()
        return AiInferenceResponse(
            text,
            AiInferenceUsage(model, model, "Eval", usage?.optInt("prompt_tokens") ?: 0, usage?.optInt("completion_tokens") ?: 0, 0, 0, elapsed)
        )
    }
}
