package com.venusta.server.inference

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The request to the engine for one answer, with the whole chat: the engine stores nothing. */
internal fun engineRequest(session: InferenceSession, history: List<JsonElement>): JsonObject = buildJsonObject {
    put("model", session.settings.activeModel)
    put("instructions", session.systemPrompt)
    put("input", JsonArray(history))
    put("stream", true)
    put("store", false)
    put("cache_prompt", true)
    // The engine counts thinking as output, so the request limit is the answer plus the thinking budget.
    put("max_output_tokens", session.settings.maxOutputTokens + session.settings.thinkingReserve)
    if (session.settings.thinkingReserve == 0) put("reasoning", buildJsonObject { put("effort", "none") })
    else {
        put("reasoning_budget_tokens", session.settings.thinkingReserve)
        // Without this line, a model stopped mid-thought goes on thinking in the visible answer.
        put("reasoning_budget_message", THINKING_BUDGET_MESSAGE)
    }
    put("temperature", session.settings.temperature)
    put("top_k", session.settings.topK)
    put("top_p", session.settings.topP)
    put("seed", session.settings.seed)
    put("parallel_tool_calls", session.parallelToolCalls)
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

internal const val THINKING_BUDGET_MESSAGE = "\n\nThe thinking budget is used up. I write the final answer now.\n"
