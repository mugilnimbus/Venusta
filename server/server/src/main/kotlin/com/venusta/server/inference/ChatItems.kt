package com.venusta.server.inference

import io.ktor.server.application.call
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Items of a chat in the shape of the Responses API: user messages, tool calls and tool results. */
internal const val MAX_INPUT_CHARS = 20_000

internal fun userInputItem(text: String): JsonObject = buildJsonObject {
    put("role", "user")
    put("content", buildJsonArray { add(buildJsonObject { put("type", "input_text"); put("text", text) }) })
}

internal fun isToolOutputItem(item: JsonElement): Boolean =
    (item as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == "function_call_output"

internal fun isUserMessageItem(item: JsonElement): Boolean {
    val objectItem = item as? JsonObject ?: return false
    return (objectItem["type"]?.jsonPrimitive?.contentOrNull ?: "message") == "message" && objectItem["role"]?.jsonPrimitive?.contentOrNull == "user"
}

/** A turn that returns the results of tool calls: one function_call_output item for each call, with its ID. Null for any other input. */
internal fun toolOutputInput(input: JsonElement?): List<JsonObject>? {
    val items = (input as? JsonArray)?.filterIsInstance<JsonObject>()?.takeIf { it.isNotEmpty() && it.size == input.size && it.all(::isToolOutputItem) } ?: return null
    return items.map { item ->
        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val output = item["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(callId.isNotBlank() && callId.length <= 128) { "A tool result needs the call_id of its tool call" }
        require(output.isNotBlank() && output.length <= MAX_INPUT_CHARS) { "A tool result must contain 1-$MAX_INPUT_CHARS characters" }
        buildJsonObject { put("type", "function_call_output"); put("call_id", callId); put("output", output) }
    }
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

internal fun responsesInputText(input: JsonElement): String = when (input) {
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

internal fun JsonObject.text(field: String): String? = (get(field) as? JsonPrimitive)?.contentOrNull
