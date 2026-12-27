package com.venusta.server.inference

import com.venusta.server.database.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ChatHistoryTest {
    private fun history(tokens: Int = 10_000, fixed: Int = 100, context: JsonElement? = null) = ChatHistory(tokens, fixed, context)
    private fun text(item: JsonElement, block: Int = 0) = item.jsonObject["content"]!!.jsonArray[block].jsonObject["text"]!!.jsonPrimitive.content
    private fun ChatHistory.exchange(question: String, vararg answers: String) = add(listOf(userInputItem(question)), answers.map(::JsonPrimitive), 0)

    @Test fun `each request repeats the context message and the whole chat in order`() {
        val history = history(context = userInputItem("Overview"))
        history.exchange("one", "first answer")
        val items = history.itemsWith(listOf(userInputItem("two")))
        assertEquals("Overview", text(items[0])); assertEquals("one", text(items[1]))
        assertEquals(JsonPrimitive("first answer"), items[2]); assertEquals("two", text(items[3]))
    }

    @Test fun `a full chat loses its oldest exchanges whole and the model is told`() {
        val history = history(tokens = 600)
        repeat(12) { history.exchange("question $it " + "x".repeat(200), "answer $it", "extra $it") }
        assertTrue(history.dropped > 0)
        assertEquals(12, history.dropped + history.exchanges.size)
        assertTrue(history.exchanges.all { it.size == 3 })
        val first = history.itemsWith(listOf(userInputItem("now"))).first()
        assertEquals(contextNote(history.dropped), text(first))
        assertTrue(text(first, 1).startsWith("question ${history.dropped}"))
    }

    @Test fun `a chat keeps at most the exchange limit`() {
        val history = history()
        repeat(MAX_HISTORY_EXCHANGES + 5) { history.exchange("q$it") }
        assertEquals(MAX_HISTORY_EXCHANGES, history.exchanges.size)
        assertEquals("q5", text(history.exchanges.first().first()))
    }

    @Test fun `trimming never leaves a tool result without its call`() {
        val history = history(tokens = 600)
        history.exchange("question " + "x".repeat(900), "call")
        history.add(listOf(buildJsonObject { put("type", "function_call_output"); put("call_id", "c1"); put("output", "y".repeat(900)) }), listOf(JsonPrimitive("answer")), 0)
        history.exchange("next", "answer")
        assertFalse(isToolOutputItem(history.exchanges.first().first()))
    }

    @Test fun `the room follows the token count of the engine`() {
        val history = history(tokens = 2_688, fixed = 22)
        val input = JsonPrimitive("9.99 ".repeat(100))
        // Numbers: one token for every 1.5 characters.
        history.add(listOf(input), listOf(JsonPrimitive("50.50")), ((22 + input.toString().length) / 1.5).toLong())
        assertEquals(1.5, history.charactersPerToken, 0.01)
        assertEquals((2_688 * history.charactersPerToken).toInt() - 22, history.roomCharacters())
    }
}
