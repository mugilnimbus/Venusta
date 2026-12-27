package com.venusta.server.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class EngineEventsTest {
    private val events = EngineEvents("resp_1", contextLimit = 16_384)
    private fun data(line: String?) = Json.parseToJsonElement(line!!.removePrefix("data: ")).jsonObject

    @Test fun `text and blank lines pass unchanged`() {
        val line = """data: {"type":"response.output_text.delta","delta":"Hi"}"""
        assertEquals(Json.parseToJsonElement(line.removePrefix("data: ")), data(events.forward(line)))
        assertEquals("", events.forward(""))
        assertEquals("event: response.output_text.delta", events.forward("event: response.output_text.delta"))
    }

    @Test fun `the model's thinking never reaches the phone`() {
        assertNull(events.forward("""data: {"type":"response.reasoning_text.delta","delta":"hmm"}"""))
        assertNull(events.forward("""data: {"type":"response.output_item.added","item":{"type":"reasoning"}}"""))
        val done = data(events.forward("""data: {"type":"response.completed","response":{"id":"x","output":[{"type":"reasoning"},{"type":"message"}]}}"""))
        assertEquals(1, done["response"]!!.jsonObject["output"]!!.jsonArray.size)
        assertEquals(1, events.output.size)
    }

    @Test fun `the finished answer has the server's ID and the token count, not the engine's details`() {
        assertFalse(events.completed)
        val done = data(events.forward("""data: {"type":"response.completed","timings":{},"response":{"id":"x","model":"gemma","output":[],"usage":{"input_tokens":70,"output_tokens":5,"input_tokens_details":{"cached_tokens":60}}}}"""))
        val response = done["response"]!!.jsonObject
        assertEquals("resp_1", response.text("id"))
        assertFalse("model" in response || "timings" in done)
        assertEquals("70", response["venusta_telemetry"]!!.jsonObject.text("context_tokens"))
        assertEquals(InferenceUsage(70, 60, 5), events.usage)
        assertTrue(events.completed)
    }
}
