package com.venusta.server.inference

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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
            parallelToolCalls = request["parallel_tool_calls"]?.jsonPrimitive?.booleanOrNull == true,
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

/** A reply schema from the phone: one JSON object of at most [MAX_RESPONSE_SCHEMA_CHARS] characters. */
internal fun parseResponseSchema(text: String): JsonObject {
    require(text.length <= MAX_RESPONSE_SCHEMA_CHARS) { "The reply schema must be at most $MAX_RESPONSE_SCHEMA_CHARS characters" }
    return runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        ?: throw IllegalArgumentException("The reply schema must be one JSON object")
}

private const val MAX_RESPONSE_SCHEMA_CHARS = 32_000

private const val MAX_TOOLS_CHARS = 32_000

private const val MAX_TOOLS = 32

private val TOOL_NAME = Regex("^[A-Za-z0-9_]{1,64}$")
