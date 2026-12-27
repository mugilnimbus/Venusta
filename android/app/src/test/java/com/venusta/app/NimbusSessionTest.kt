package com.venusta.app

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusException
import com.nimbus.ai.sdk.Turn
import com.nimbus.ai.sdk.Usage
import com.nimbus.ai.sdk.testing.FakeNimbusClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Nimbus AI keeps no chat, so every request must carry the right one (ADR 0016). */
@RunWith(RobolectricTestRunner::class)
class NimbusSessionTest {
    private val nimbus = FakeNimbusClient()
    private val transcript = ChatTranscript()

    private fun session(overview: String? = "Cash EUR 80.00", tools: Boolean = true) = runBlocking {
        val base = AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Transcribe", transcript = transcript, maxOutputTokens = 384)
        val config = if (tools) assistantNativeSessionConfig(base, FinanceAssistantSettings(), overview, AssistantToolSet.CORE) else base
        NimbusSession(nimbus, config, nimbus.status()) { byteArrayOf(1, 2, 3) }
    }

    private fun words(turns: List<Turn>) = turns.joinToString("\n")
    private fun used(tokens: Int) = Usage(tokens, 0, 20, tokens, 8_192)

    @Test
    fun eachRequestCarriesTheWholeChatUnchanged() = runBlocking {
        val session = session()
        nimbus.willAnswer("  Hello,\n\nthere. ")
        nimbus.willAnswer("Yes")
        session.sendUserMessageDetailed("Hi")
        session.sendUserMessageDetailed("Still there?")
        val (first, second) = nimbus.requests
        // Nimbus AI reads only the new part if the earlier part, the instructions and the tools are exactly the same.
        assertEquals(first.conversation + Turn.Assistant("  Hello,\n\nthere. ") + Turn.User("Still there?"), second.conversation)
        assertEquals(first.copy(conversation = emptyList()), second.copy(conversation = emptyList()))
        assertEquals(session.sessionId, first.conversationKey)
        assertTrue(first.conversation.first().toString().contains("Cash EUR 80.00"))
        assertEquals(384, first.maxOutputTokens)
    }

    @Test
    fun everyToolCallOfAReplyGetsItsResultInOneRequest() = runBlocking {
        val session = session()
        nimbus.willCallTools("add_expense" to """{"amount":8}""", "add_expense" to """{"amount":23.5}""")
        nimbus.willAnswer("Ready.")
        val reply = session.sendUserMessageDetailed("Spent 8 and 23.50")
        assertEquals("call_1", JSONObject(reply.text).getString("id"))
        assertEquals("call_2", JSONObject(reply.moreToolCalls.single()).getString("id"))
        session.sendToolResultsDetailed(listOf("call_1" to "{}", "call_2" to "{}"))
        assertEquals(
            listOf(
                Turn.ToolCall("call_1", "add_expense", """{"amount":8}"""), Turn.ToolCall("call_2", "add_expense", """{"amount":23.5}"""),
                Turn.ToolResult("call_1", "{}"), Turn.ToolResult("call_2", "{}")
            ), nimbus.requests.last().conversation.takeLast(4)
        )
    }

    private fun request(question: String, overview: String? = null) = JSONObject().put("session_context", JSONObject().put("today", "2026-12-26"))
        .apply { if (overview != null) put("ledger_update", overview) }.put("user_message", question).toString()

    /** Old look-ups fill the context and mislead the model, but it must still see that it looks things up. */
    @Test
    fun whatAnOldLookUpReturnedLeavesAChatThatIsHalfFull() = runBlocking {
        val session = session(overview = "Cash EUR 80.00")
        nimbus.willAnswer("I think 55")
        nimbus.willCallTools("find_activity" to """{"category":"Food"}""")
        nimbus.willAnswer("You spent EUR 55.00 on food.", usage = used(4_500))
        nimbus.willAnswer("Yes")
        session.sendUserMessageDetailed(request("Food this month?", overview = "Cash EUR 70.00"))
        session.sendUserMessageDetailed(unknownAmountRequest())
        session.sendToolResultDetailed("call_1", """{"entries":["old look-up"]}""")
        assertTrue("the running turn keeps its look-up", words(nimbus.requests.last().conversation).contains("old look-up"))
        session.sendUserMessageDetailed(request("And my largest expense?"))
        val sent = nimbus.requests.last().conversation
        assertEquals(listOf("Food this month?", "And my largest expense?"), sent.drop(1).filterIsInstance<Turn.User>().map { JSONObject(it.text).getString("user_message") })
        assertEquals(Turn.ToolCall("call_1", "find_activity", """{"category":"Food"}"""), sent[2])
        assertTrue((sent[3] as Turn.ToolResult).toString().contains("Look it up again"))
        assertEquals(Turn.Assistant("You spent EUR 55.00 on food."), sent[4])
        assertEquals(6, sent.size)
        assertTrue("the newest balances", words(sent).contains("Cash EUR 70.00") && !words(sent).contains("Cash EUR 80.00"))
        assertEquals("only the newest date", 1, words(sent).split("session_context").size - 1)
        assertTrue("the app still has the whole chat", transcript.forOpening().toString().contains("old look-up"))
    }

    @Test
    fun aShortChatIsNotChangedSoThatFollowUpsStayFast() = runBlocking {
        val session = session()
        nimbus.willCallTools("find_activity" to "{}")
        nimbus.willAnswer("EUR 55.00", usage = used(3_000))
        nimbus.willAnswer("Yes")
        session.sendUserMessageDetailed(request("Food?"))
        session.sendToolResultDetailed("call_1", """{"entries":[]}""")
        val before = nimbus.requests.last().conversation
        session.sendUserMessageDetailed(request("And last month?"))
        assertEquals(before, nimbus.requests.last().conversation.take(before.size))
    }

    @Test
    fun aCardStaysInTheChatSoThatItCanBeCorrected() = runBlocking {
        val session = session()
        nimbus.willCallTools("add_expense" to """{"amount":12}""")
        nimbus.willAnswer("Ready.", usage = used(4_500))
        nimbus.willAnswer("Yes")
        session.sendUserMessageDetailed(request("Lunch 12"))
        session.sendToolResultDetailed("call_1", """{"status":"OK"}""")
        session.sendUserMessageDetailed(request("No, make it 15"))
        val sent = nimbus.requests.last().conversation
        assertTrue(sent.contains(Turn.ToolCall("call_1", "add_expense", """{"amount":12}""")) && sent.contains(Turn.ToolResult("call_1", """{"status":"OK"}""")))
    }

    @Test
    fun aToolCallThatWasNeverAnsweredIsNotSentAgain() = runBlocking {
        val session = session()
        nimbus.willCallTools("add_expense" to """{"amount":8}""")
        nimbus.willAnswer("Hello")
        session.sendUserMessageDetailed("Spent 8")
        session.sendUserMessageDetailed("Hi")
        assertTrue(nimbus.requests.last().conversation.none { it is Turn.ToolCall })
    }

    @Test
    fun aChatThatDoesNotFitLosesItsOldHalfButNotTheRunningTurnOrTheNewestOverview() = runBlocking {
        val session = session(overview = "Cash EUR 80.00")
        val long = "word ".repeat(200)
        nimbus.willAnswer("ok $long")
        session.sendUserMessageDetailed(JSONObject().put("ledger_update", "Cash EUR 55.00").put("user_message", "question 0").toString())
        for (index in 1..5) { nimbus.willAnswer("ok $long"); session.sendUserMessageDetailed("question $index") }
        nimbus.willCallTools("get_details" to "{}")
        session.sendUserMessageDetailed("question 6")
        nimbus.willFail(NimbusErrorCode.CONTEXT_EXCEEDED, requiredTokens = 9_000)
        nimbus.willAnswer("Done")
        assertTrue(session.sendToolResultDetailed("call_1", """{"rows":[]}""").text.contains("Done"))
        val sent = nimbus.requests.last().conversation
        assertFalse(words(sent).contains("question 0"))
        assertTrue(words(sent).contains("question 5"))
        assertEquals(listOf(Turn.User("question 6"), Turn.ToolCall("call_1", "get_details", "{}"), Turn.ToolResult("call_1", """{"rows":[]}""")), sent.takeLast(3))
        assertTrue("the newest overview", sent.first().toString().contains("Cash EUR 55.00") && !words(sent).contains("Cash EUR 80.00"))
        assertTrue("the app still has the whole chat", transcript.forOpening().toString().contains("question 0"))
    }

    @Test
    fun anAlmostFullContextIsShortenedBeforeTheAnswerIsCutOff() = runBlocking {
        val session = session()
        for (index in 1..4) { nimbus.willAnswer("fine ".repeat(100), usage = used(if (index == 4) 7_900 else 3_000)); session.sendUserMessageDetailed("question $index") }
        nimbus.willAnswer("Yes", usage = used(4_000))
        session.sendUserMessageDetailed("question 5")
        assertFalse(words(nimbus.requests.last().conversation).contains("question 1"))
        val afterShortening = nimbus.requests.last().conversation
        nimbus.willAnswer("Yes")
        session.sendUserMessageDetailed("question 6")
        assertEquals("the chat then only grows again", afterShortening, nimbus.requests.last().conversation.take(afterShortening.size))
    }

    @Test
    fun aMessageThatNeverFitsEndsWithAnError() = runBlocking {
        nimbus.willFail(NimbusErrorCode.CONTEXT_EXCEEDED, requiredTokens = 9_000)
        val failure = runCatching { session().sendUserMessageDetailed("too long") }.exceptionOrNull()
        assertTrue(assistantErrorText(failure!!), assistantErrorText(failure).contains("too long"))
        assertEquals(1, nimbus.requests.size)
    }

    @Test
    fun aFailureIsNotRecordedAndNamesItsCode() = runBlocking {
        nimbus.willFail(NimbusErrorCode.ENGINE_FAILED, afterText = "Half")
        val failure = runCatching { session().sendUserMessageDetailed("Hi") }.exceptionOrNull() as NimbusException
        assertEquals(NimbusErrorCode.ENGINE_FAILED, failure.error.code)
        assertTrue(transcript.isEmpty())
    }

    @Test
    fun aCutOffAnswerIsReported() = runBlocking {
        nimbus.willAnswer("You have 1 entry and", FinishReason.LENGTH)
        assertTrue(session().sendUserMessageDetailed("Hi").cutOff)
    }

    @Test
    fun aToolRequestWrittenAsTextGetsItsResultAsAMessage() = runBlocking {
        val session = session()
        nimbus.willAnswer("""{"type":"tool_call","id":"3","name":"find_activity","arguments":{}}""")
        nimbus.willAnswer("Nothing.")
        session.sendUserMessageDetailed("Spending?")
        session.sendToolResultDetailed("3", "{}")
        assertTrue((nimbus.requests.last().conversation.last() as Turn.User).text.contains("tool_result"))
    }

    @Test
    fun aReceiptIsOneRequestWithItsPictureAndNoTools() = runBlocking {
        nimbus.willAnswer("Milk 2.40")
        val reply = session(tools = false).sendUserMessageDetailed("Read this", android.net.Uri.EMPTY)
        assertEquals("Milk 2.40", reply.text)
        val request = nimbus.requests.single()
        assertEquals(1, (request.conversation.single() as Turn.User).attachments.size)
        assertTrue(request.tools.isEmpty())
        assertNull(request.conversationKey)
    }

    /** Nimbus AI refuses a schema with a keyword that its contract does not list. */
    @Test
    fun theInvoiceSchemaUsesOnlyKeywordsOfTheContract() {
        val keywords = setOf("type", "properties", "required", "items", "enum", "additionalProperties", "minItems", "maxItems", "title", "description")
        fun check(schema: JSONObject) {
            assertEquals(emptySet<String>(), schema.keys().asSequence().toSet() - keywords)
            schema.optJSONObject("properties")?.let { fields -> fields.keys().forEach { check(fields.getJSONObject(it)) } }
            schema.optJSONObject("items")?.let(::check)
        }
        val schema = InvoiceIntelligence.categorySchema(20, List(40) { "Category number $it" }, document = true)
        check(JSONObject(schema))
        assertTrue("${schema.length}", schema.length < 16_000)
        val tools = JSONArray(AssistantToolServer.responsesTools(AssistantToolServer.definitions(AssistantToolSet.CORE)))
        assertTrue(tools.length() <= 64 && tools.toString().length < 64_000)
    }
}
