package com.venusta.server.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class ChatItemsTest {
    @Test fun `each tool result needs the ID of its call`() {
        fun input(item: String) = Json.parseToJsonElement("[$item]")
        assertEquals("c1", toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":"{}"}"""))!!.single().text("call_id"))
        assertEquals(listOf("c1", "c2"), toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":"{}"},{"type":"function_call_output","call_id":"c2","output":"{}"}"""))!!.map { it.text("call_id") })
        assertNull(toolOutputInput(input("""{"role":"user","content":"hi"}""")))
        assertFailsWith<IllegalArgumentException> { toolOutputInput(input("""{"type":"function_call_output","output":"{}"}""")) }
        assertFailsWith<IllegalArgumentException> { toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":""}""")) }
    }

    @Test fun `the history keeps only what the engine needs of a tool call`() {
        val call = Json.parseToJsonElement("""{"type":"function_call","id":"fc_1","status":"completed","call_id":"c1","name":"find","arguments":"{}"}""")
        assertEquals(setOf("type", "call_id", "name", "arguments"), historyOutputItem(call).jsonObject.keys)
    }

    @Test fun `the text of an input is found in each of its shapes`() {
        assertEquals("hi", responsesInputText(JsonPrimitive("hi")))
        assertEquals("hi", responsesInputText(JsonArray(listOf(userInputItem("hi")))))
        assertEquals("hi", responsesInputText(Json.parseToJsonElement("""[{"role":"user","content":"hi"}]""")))
    }
}
