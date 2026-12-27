package com.venusta.server.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

class ChatOpeningTest {
    private val answer = Json.parseToJsonElement("""{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Lunch saved"}]}""")
    private val call = Json.parseToJsonElement("""{"type":"function_call","id":"fc_1","call_id":"c1","name":"list_accounts","arguments":"{}"}""")
    private val result = Json.parseToJsonElement("""{"type":"function_call_output","call_id":"c1","output":"{}"}""")
    private fun open(vararg input: JsonElement) = openingFromResponsesRequest(buildJsonObject { put("instructions", "Rules"); put("input", JsonArray(input.toList())) })

    @Test fun `leading user messages are background and the last one is the question`() {
        val opening = open(userInputItem("Ledger overview"), userInputItem("How much this month?"))
        assertEquals("Rules", opening.request.systemPrompt)
        assertEquals("Ledger overview", opening.request.contextMessage)
        assertEquals("How much this month?", responsesInputText(opening.input))
        assertTrue(opening.history.isEmpty())
    }

    @Test fun `an earlier chat comes along as whole exchanges`() {
        val opening = open(userInputItem("Ledger overview"), userInputItem("Lunch 12"), answer, userInputItem("How many accounts?"), call, result, userInputItem("And now?"))
        assertEquals("Ledger overview", opening.request.contextMessage)
        assertEquals(listOf(2, 2, 1), opening.history.map { it.size })
        assertEquals("And now?", responsesInputText(opening.input))
    }

    @Test fun `a request without instructions or with a reply to nothing is refused`() {
        assertFailsWith<IllegalArgumentException> { openingFromResponsesRequest(buildJsonObject { put("input", "hi") }) }
        assertFailsWith<IllegalArgumentException> { carriedExchanges(listOf(answer)) }
    }

    @Test fun `tools need a type, a unique name and parameters, and lose other fields`() {
        val tool = """{"type":"function","name":"add_expense","description":"Money spent.","parameters":{"type":"object"},"extra":1}"""
        assertEquals(setOf("type", "name", "description", "parameters"), parseSessionTools("[$tool]").single().jsonObject.keys)
        listOf("[]", "{}", "not json", "[$tool,$tool]", """[{"type":"function","name":"a b","parameters":{}}]""", """[{"type":"function","name":"a"}]""")
            .forEach { assertFailsWith<IllegalArgumentException>(it) { parseSessionTools(it) } }
    }

    @Test fun `a reply schema is one JSON object of limited size`() {
        assertEquals(1, parseResponseSchema("""{"type":"object"}""").size)
        listOf("[1]", "not json", """{"description":"${"x".repeat(32_000)}"}""").forEach { assertFailsWith<IllegalArgumentException> { parseResponseSchema(it) } }
    }
}
