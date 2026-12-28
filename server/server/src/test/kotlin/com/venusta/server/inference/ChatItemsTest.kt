package com.venusta.server.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

class ChatItemsTest {
    @Test fun `each tool result needs the ID of its call`() {
        fun input(item: String) = Json.parseToJsonElement("[$item]")
        assertEquals("c1", toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":"{}"}"""))!!.single().text("call_id"))
        assertEquals(listOf("c1", "c2"), toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":"{}"},{"type":"function_call_output","call_id":"c2","output":"{}"}"""))!!.map { it.text("call_id") })
        assertNull(toolOutputInput(input("""{"role":"user","content":"hi"}""")))
        assertFailsWith<IllegalArgumentException> { toolOutputInput(input("""{"type":"function_call_output","output":"{}"}""")) }
        assertFailsWith<IllegalArgumentException> { toolOutputInput(input("""{"type":"function_call_output","call_id":"c1","output":""}""")) }
    }
}
