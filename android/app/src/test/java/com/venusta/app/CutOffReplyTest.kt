package com.venusta.app

import android.net.Uri
import com.sun.net.httpserver.HttpServer
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** A reply that stopped at a length limit is never shown or used as if it were complete. */
class CutOffReplyTest {
    private class Scripted(vararg replies: AiInferenceResponse) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        override val sessionId = "test"
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = replies.removeFirst()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = replies.removeFirst()
        override suspend fun close() = Unit
    }

    private fun reply(text: String, cutOff: Boolean = false) =
        AiInferenceResponse(text, AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0), cutOff)

    private val lookUp = reply("""{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}""")

    private fun run(vararg replies: AiInferenceResponse) = runBlocking {
        AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(Scripted(*replies), "What did I spend?", "What did I spend?", "c") as AssistantTurnOutcome.Answer
    }

    @Test
    fun aCutOffAnswerSaysSoAndIsNotMarkedAsChecked() {
        val answer = run(lookUp, reply(nativeTextDirective("You have 1 entry and"), cutOff = true))
        assertEquals("You have 1 entry and$CUT_OFF_NOTE", answer.text)
        assertFalse(answer.authoritative)
    }

    @Test
    fun onlyTheLastReplyOfATurnDecides() {
        val answer = run(reply(nativeTextDirective("Let me think about"), cutOff = true), reply(nativeTextDirective("Hello.")))
        assertEquals("Hello.", answer.text)
    }

    private fun send(status: String, text: String): Result<AiInferenceResponse> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/responses") { exchange ->
                exchange.requestBody.readBytes()
                val output = if (text.isEmpty()) "[]" else """[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"$text"}]}]"""
                val stream = "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r1\",\"status\":\"$status\",\"output\":$output}}\n\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }
        val endpoint = ResponsesEndpoint(RemoteCredentials("http://127.0.0.1:${server.address.port}", "token") { it }, label = "Nimbus AI", modelName = null)
        return try {
            runBlocking { runCatching { ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "", tools = "[]")).sendUserMessageDetailed("Hi") } }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun theStatusOfAFinishedResponseTellsWhetherItIsComplete() {
        assertTrue(send("incomplete", "Milk 2.40").getOrThrow().cutOff)
        assertFalse(send("completed", "Milk 2.40").getOrThrow().cutOff)
    }

    /** A card that a tool prepared must not be lost with the words that did not fit. */
    @Test
    fun aCutOffWithoutTextAfterAToolKeepsTheTurn() {
        val text = responseDirective(org.json.JSONObject("""{"output":[]}"""), "", nativeTools = true, afterToolResult = true, cutOff = true)
        assertTrue(text, AssistantDirectiveParser.parse(text) is AssistantModelDirective.Final)
    }

    @Test
    fun aCutOffWithoutAnyTextIsAnError() {
        assertTrue(send("incomplete", "").exceptionOrNull()!!.message!!.contains("length limit"))
    }
}
