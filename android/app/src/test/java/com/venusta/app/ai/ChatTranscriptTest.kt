package com.venusta.app.ai

import com.venusta.app.assistant.ASSISTANT_REPLY_TOKENS
import com.venusta.app.assistant.AssistantToolSet
import com.venusta.app.assistant.FinanceAssistantSettings
import com.venusta.app.assistant.assistantSessionConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0014: the app keeps the chat, so a new engine chat opens with the whole conversation. */
class ChatTranscriptTest {
    private fun user(text: String) = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text))))
    private fun reply(text: String) = JSONArray().put(JSONObject().put("type", "message").put("role", "assistant").put("id", "msg_1")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text))))
    private fun call(id: String) = JSONArray().put(JSONObject().put("type", "function_call").put("id", "fc_$id").put("call_id", id).put("name", "list_accounts").put("arguments", "{}"))
    private fun result(id: String) = JSONArray().put(JSONObject().put("type", "function_call_output").put("call_id", id).put("output", "{}"))

    @Test fun `keeps user messages replies and tool turns in order`() {
        val transcript = ChatTranscript()
        transcript.record(user("How many accounts?"), call("c1"), "")
        transcript.record(result("c1"), reply("Two"), "")
        val items = transcript.forOpening()
        assertEquals(listOf("message", "function_call", "function_call_output", "message"), items.map { it.optString("type", "message") })
        assertFalse(items[1].has("id"))
        assertEquals("Two", items[3].getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test fun `streamed text stands in for a missing reply item`() {
        val transcript = ChatTranscript()
        transcript.record(user("Hi"), JSONArray(), "Hello")
        assertEquals("assistant", transcript.forOpening().last().getString("role"))
    }

    @Test fun `a photo is kept as its text only`() {
        val transcript = ChatTranscript()
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", "Scan this"))
            .put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,AAAA"))))
        transcript.record(input, reply("Done"), "")
        assertFalse(transcript.forOpening().first().toString().contains("input_image"))
    }

    @Test fun `a tool call without its result is left out of an opening`() {
        val transcript = ChatTranscript()
        transcript.record(user("Accounts?"), call("c1"), "")
        assertEquals(1, transcript.forOpening().size)
    }

    @Test fun `the oldest whole exchanges drop past the limit`() {
        val transcript = ChatTranscript(maxCharacters = 600)
        repeat(6) { index ->
            transcript.record(user("question $index"), call("c$index"), "")
            transcript.record(result("c$index"), reply("answer $index"), "")
        }
        val items = transcript.forOpening()
        assertTrue(items.sumOf { it.toString().length } <= 600)
        assertEquals("user", items.first().getString("role"))
        assertTrue(items.last().toString().contains("answer 5"))
    }

    @Test fun `a long chat fits a smaller engine and stays whole for a larger one`() {
        val transcript = ChatTranscript()
        val rows = """{"rows":"${"12.50 EUR Bank 2026-12-25 ".repeat(120)}"}"""
        repeat(8) { index ->
            transcript.record(user("question $index"), call("c$index"), "")
            transcript.record(JSONArray().put(JSONObject().put("type", "function_call_output").put("call_id", "c$index").put("output", rows)), reply("answer $index"), "")
        }
        val whole = transcript.forOpening()
        val small = transcript.forOpening(5_000)
        assertTrue(small.sumOf { it.toString().length } <= 5_000)
        // Every question and answer still fits; the newest look-up stays only while there is room for it.
        repeat(8) { index -> assertTrue(small.any { "question $index" in it.toString() } && small.any { "answer $index" in it.toString() }) }
        val calls = small.filter { it.optString("type") == "function_call" }.map { it.getString("call_id") }
        assertEquals(calls, small.filter { it.optString("type") == "function_call_output" }.map { it.getString("call_id") })
        // The oldest exchanges go when the words alone are too long, and nothing at all may fit.
        assertTrue(transcript.forOpening(600).let { "answer 7" in it.last().toString() && it.none { item -> "question 0" in item.toString() } })
        assertTrue(transcript.forOpening(0).isEmpty())
        assertEquals(whole.map(JSONObject::toString), transcript.forOpening().map(JSONObject::toString))
    }

    @Test fun `the chat that moves to the phone leaves room for the request and the reply`() {
        val settings = FinanceAssistantSettings()
        val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), settings, "Bank EUR 870.52. ".repeat(60), AssistantToolSet.CORE)
            .copy(maxOutputTokens = ASSISTANT_REPLY_TOKENS)
        val limit = carriedChatLimit(config, contextTokens = 8_192)
        assertTrue("$limit", limit >= 2_000)
        val fixed = (config.systemPrompt.length + config.tools!!.length + config.contextMessage!!.length) / 3
        assertTrue(fixed + limit * 2 / 5 + ASSISTANT_REPLY_TOKENS < 8_192)
        assertEquals(0, carriedChatLimit(config, contextTokens = 1_024))
    }

    @Test fun `an opening request carries the earlier chat after the overview`() {
        val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), "Cash EUR 80.00")
        val transcript = ChatTranscript()
        transcript.record(user("Lunch 12"), reply("Saved"), "")
        val body = responsesRequestBody(config, null, user("And now?"), transcript.forOpening())
        val input = body.getJSONArray("input")
        assertEquals(4, input.length())
        assertTrue(input.getJSONObject(0).toString().contains("Cash EUR 80.00"))
        assertTrue(input.getJSONObject(3).toString().contains("And now?"))
    }
}
