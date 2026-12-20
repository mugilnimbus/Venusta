package com.venusta.app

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

    @Test fun keepsUserMessagesRepliesAndToolTurnsInOrder() {
        val transcript = ChatTranscript()
        transcript.record(user("How many accounts?"), call("c1"), "")
        transcript.record(result("c1"), reply("Two"), "")
        val items = transcript.forOpening()
        assertEquals(listOf("message", "function_call", "function_call_output", "message"), items.map { it.optString("type", "message") })
        assertFalse(items[1].has("id"))
        assertEquals("Two", items[3].getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test fun streamedTextStandsInForAMissingReplyItem() {
        val transcript = ChatTranscript()
        transcript.record(user("Hi"), JSONArray(), "Hello")
        assertEquals("assistant", transcript.forOpening().last().getString("role"))
    }

    @Test fun aPhotoIsKeptAsItsTextOnly() {
        val transcript = ChatTranscript()
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", "Scan this"))
            .put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,AAAA"))))
        transcript.record(input, reply("Done"), "")
        assertFalse(transcript.forOpening().first().toString().contains("input_image"))
    }

    @Test fun aToolCallWithoutItsResultIsLeftOutOfAnOpening() {
        val transcript = ChatTranscript()
        transcript.record(user("Accounts?"), call("c1"), "")
        assertEquals(1, transcript.forOpening().size)
    }

    @Test fun theOldestWholeExchangesDropPastTheLimit() {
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

    @Test fun anOpeningRequestCarriesTheEarlierChatAfterTheOverview() {
        val config = assistantNativeSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), "Cash EUR 80.00")
        val transcript = ChatTranscript()
        transcript.record(user("Lunch 12"), reply("Saved"), "")
        val body = responsesRequestBody(config, null, user("And now?"), transcript.forOpening())
        val input = body.getJSONArray("input")
        assertEquals(4, input.length())
        assertTrue(input.getJSONObject(0).toString().contains("Cash EUR 80.00"))
        assertTrue(input.getJSONObject(3).toString().contains("And now?"))
    }
}
