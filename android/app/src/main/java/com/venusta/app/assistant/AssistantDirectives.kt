package com.venusta.app.assistant

import org.json.JSONObject

sealed interface AssistantModelDirective {
    data class ToolCall(val id: String, val name: String, val arguments: JSONObject) : AssistantModelDirective
    data class Final(val message: String) : AssistantModelDirective
    data class Clarification(val message: String) : AssistantModelDirective
}

internal object AssistantDirectiveParser {
    fun parse(raw: String): AssistantModelDirective {
        val clean = raw.replace(Regex("(?s)<think>.*?</think>"), "").trim()
        val objectText = extractObject(clean)
        val start = clean.indexOf(objectText)
        require(clean.substring(0, start).isBlank() && clean.substring(start + objectText.length).isBlank()) {
            "Response must contain exactly one JSON object and no other text"
        }
        val value = JSONObject(objectText).let(::unwrap)
        return when (val type = value.requireShortString("type", 24)) {
            // Small models sometimes put the tool's name in "type"; the intent is plain, so accept it.
            in FinanceAssistantTools.TOOL_NAMES -> AssistantModelDirective.ToolCall(
                value.optString("id").ifBlank { "1" }.take(100), type, value.optJSONObject("arguments") ?: JSONObject()
            )
            "tool_call" -> AssistantModelDirective.ToolCall(
                value.requireShortString("id", 100),
                value.requireShortString("name", 80),
                value.optJSONObject("arguments") ?: JSONObject()
            )
            "final" -> AssistantModelDirective.Final(validateAssistantMessage(value.getString("message"), 4_000))
            "clarification" -> AssistantModelDirective.Clarification(validateAssistantMessage(value.getString("message"), 1_000))
            else -> error("type must be tool_call, final, or clarification")
        }
    }

    /**
     * Small models sometimes wrap the directive in its own kind: {"tool_call": {...}}. The intent is plain,
     * so the one inner object is read as the directive. Anything else is left for the repair turn.
     */
    private fun unwrap(value: JSONObject): JSONObject {
        if (value.has("type") || value.length() != 1) return value
        val kind = value.keys().next()
        val inner = value.optJSONObject(kind) ?: return value
        if (kind !in setOf("tool_call", "final", "clarification")) return value
        if (!inner.has("type")) inner.put("type", kind)
        return inner
    }

    private fun extractObject(value: String): String {
        val start = value.indexOf('{')
        require(start >= 0) { "Response did not contain a JSON directive" }
        var depth = 0
        var quoted = false
        var escaped = false
        for (index in start until value.length) {
            val char = value[index]
            if (escaped) escaped = false
            else if (char == '\\' && quoted) escaped = true
            else if (char == '"') quoted = !quoted
            else if (!quoted && char == '{') depth++
            else if (!quoted && char == '}' && --depth == 0) return value.substring(start, index + 1)
        }
        error("Response contained incomplete JSON")
    }
}

internal fun validateAssistantMessage(value: String, maxLength: Int): String {
    val clean = value.trim()
    require(clean.isNotBlank() && clean.length <= maxLength) { "Assistant message is empty or too long" }
    require(clean.none { it.code in 0..8 || it.code in 11..12 || it.code in 14..31 }) { "Assistant message contains hidden control characters" }
    return clean
}

private fun JSONObject.requireShortString(key: String, maxLength: Int): String {
    val value = getString(key).trim()
    require(value.isNotBlank() && value.length <= maxLength) { "$key is empty or too long" }
    return value
}
