package com.venusta.server.inference

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the engine has to be told again with every request, and how much of it fits. [tokenBudget] is the context less
 * the answer and thinking reserve. [fixedCharacters] and [contextItem] are sent every time and are never trimmed.
 * One exchange is the input items, then every output item of that reply; it is kept or dropped whole.
 */
internal class ChatHistory(private val tokenBudget: Int, private val fixedCharacters: Int, private val contextItem: JsonElement?) {
    private val kept = mutableListOf<List<JsonElement>>()
    val exchanges: List<List<JsonElement>> get() = kept

    /** Exchanges removed to fit the context since the chat opened; the model is told about them. */
    var dropped = 0
        private set

    /**
     * Characters of prompt per engine token, measured from the engine's own count after each reply.
     * Numbers and JSON use about 2, so a fixed 4 would let the history pass the context.
     */
    var charactersPerToken = INITIAL_CHARACTERS_PER_TOKEN
        private set

    /** Room for history and input, in measured characters. */
    fun roomCharacters(): Int = (tokenBudget * charactersPerToken - fixedCharacters).toInt().coerceAtLeast(1_024)

    fun usedTokens(): Int = ((fixedCharacters + characters()) / charactersPerToken).toInt()

    /** Puts in a chat that the app carried over (ADR 0014). */
    fun seed(exchanges: List<List<JsonElement>>) {
        kept += exchanges
        trim()
    }

    /** Everything to send with [input]. */
    fun itemsWith(input: List<JsonElement>): List<JsonElement> {
        val items = listOfNotNull(contextItem) + kept.flatten() + input
        if (dropped == 0) return items
        // The note joins an existing user message: some chat templates refuse two user turns in a row.
        return listOf(withContextNote(items.first(), contextNote(dropped))) + items.drop(1)
    }

    /** Adds one finished exchange. [promptTokens] is the engine's count of the request, or 0 when it gave none. */
    fun add(input: List<JsonElement>, output: List<JsonElement>, promptTokens: Long) {
        if (promptTokens > 0) {
            val promptCharacters = fixedCharacters + characters() + input.sumOf { it.toString().length }
            charactersPerToken = (promptCharacters.toDouble() / promptTokens).coerceIn(MIN_CHARACTERS_PER_TOKEN, MAX_CHARACTERS_PER_TOKEN)
        }
        kept += listOf(input + output.map(::historyOutputItem))
        trim()
    }

    fun clear() {
        kept.clear()
        dropped = 0
    }

    private fun characters(): Int = kept.sumOf { exchange -> exchange.sumOf { it.toString().length } }

    private fun trim() {
        val room = roomCharacters() - CONTEXT_NOTE_RESERVE_CHARS
        while (kept.size > 1 && (characters() > room || kept.size > MAX_HISTORY_EXCHANGES)) dropOldest()
        // A tool result must follow its tool call, so the history never starts with one.
        while (kept.size > 1 && isToolOutputItem(kept.first().first())) dropOldest()
    }

    private fun dropOldest() {
        kept.removeAt(0)
        dropped++
    }
}

internal const val MAX_HISTORY_EXCHANGES = 32

/** Before the first reply is measured; finance text with numbers measured about 1.9. */
internal const val INITIAL_CHARACTERS_PER_TOKEN = 2.0

internal const val MIN_CHARACTERS_PER_TOKEN = 1.0

internal const val MAX_CHARACTERS_PER_TOKEN = 4.0

internal const val CONTEXT_NOTE_RESERVE_CHARS = 400

internal fun contextNote(dropped: Int): String =
    "Context note: the $dropped oldest exchange(s) of this chat were removed to fit the model context. " +
        "Facts from them may be missing. Read the ledger with the tools, or ask the user, before you rely on them."

/** Puts [note] in front of a user message's content; any other item is returned unchanged. */
private fun withContextNote(item: JsonElement, note: String): JsonElement {
    val message = item as? JsonObject ?: return item
    val content = message["content"] as? JsonArray ?: return item
    val part = buildJsonObject { put("type", "input_text"); put("text", note) }
    return JsonObject(message + ("content" to JsonArray(listOf(part) + content)))
}
