package com.venusta.server.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The engine's own token counts of one answer. */
internal data class InferenceUsage(val inputTokens: Long = 0, val cachedInputTokens: Long = 0, val outputTokens: Long = 0)

/**
 * Turns the engine's event stream into the one that the app gets, line by line, and keeps the result.
 * The model's thinking and details about the engine stay on the server.
 */
internal class EngineEvents(val responseId: String, private val contextLimit: Int) {
    var output: List<JsonElement> = emptyList()
        private set
    var usage = InferenceUsage()
        private set
    var completed = false
        private set

    /** The line to send instead of [line], or null to send nothing. */
    fun forward(line: String): String? {
        val event = line.takeIf { it.startsWith("data:") }?.substringAfter("data:")?.let(::eventOrNull) ?: return line
        val type = event.text("type").orEmpty()
        val response = event["response"] as? JsonObject
        return when {
            type.startsWith("response.reasoning_") || event["item"]?.let(::isReasoningItem) == true -> null
            type == "response.completed" && response != null -> dataLine(event, completedResponse(response))
            else -> dataLine(event, response?.withoutEngineDetails())
        }
    }

    private fun completedResponse(response: JsonObject): JsonObject {
        completed = true
        output = (response["output"] as? JsonArray).orEmpty().filterNot(::isReasoningItem)
        usage = (response["usage"] as? JsonObject)?.let(::parseUsage) ?: InferenceUsage()
        return JsonObject(response.withoutEngineDetails() + mapOf(
            "id" to JsonPrimitive(responseId),
            "output" to JsonArray(output),
            "venusta_telemetry" to buildJsonObject {
                put("context_tokens", usage.inputTokens)
                put("context_limit", contextLimit)
            }
        ))
    }

    private fun dataLine(event: JsonObject, response: JsonObject?): String =
        "data: " + JsonObject(event.withoutEngineDetails() + listOfNotNull(response?.let { "response" to it }))
}

private val ENGINE_DETAILS = setOf("model", "system_fingerprint", "timings", "backend", "engine")

private fun JsonObject.withoutEngineDetails() = JsonObject(filterKeys { it !in ENGINE_DETAILS })

private fun eventOrNull(data: String): JsonObject? = runCatching { Json.parseToJsonElement(data) }.getOrNull() as? JsonObject

private fun isReasoningItem(item: JsonElement): Boolean = (item as? JsonObject)?.text("type") == "reasoning"

/** Reads the counts under the names of either API that the engine offers. */
private fun parseUsage(value: JsonObject): InferenceUsage {
    fun count(vararg names: String) = names.firstNotNullOfOrNull { value.text(it)?.toLongOrNull() } ?: 0L
    val details = (value["input_tokens_details"] ?: value["prompt_tokens_details"]) as? JsonObject
    return InferenceUsage(count("input_tokens", "prompt_tokens"), details?.text("cached_tokens")?.toLongOrNull() ?: 0L, count("output_tokens", "completion_tokens"))
}
