package com.venusta.app.ai

import com.sun.net.httpserver.HttpServer
import com.venusta.app.assistant.AssistantDirectiveParser
import com.venusta.app.assistant.AssistantModelDirective
import com.venusta.app.assistant.AssistantToolSet
import com.venusta.app.assistant.AssistantTurnOutcome
import com.venusta.app.assistant.AssistantTurnRunner
import com.venusta.app.assistant.FinanceAssistantSettings
import com.venusta.app.assistant.FinanceAssistantTools
import com.venusta.app.assistant.assistantSessionConfig
import com.venusta.app.eval.EvalLedger
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesAiTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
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

    @Test fun `the first request opens the chat and later requests send only new input`() {
        val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), "Cash EUR 80.00")
        val turn = org.json.JSONArray().put(JSONObject().put("role", "user").put("content", "Hi"))
        val first = responsesRequestBody(config, null, turn)
        assertEquals(config.systemPrompt, first.getString("instructions"))
        assertEquals(FinanceAssistantTools.TOOL_NAMES.size, first.getJSONArray("tools").length())
        assertEquals(2, first.getJSONArray("input").length())
        assertTrue(first.getJSONArray("input").getJSONObject(0).toString().contains("Cash EUR 80.00"))
        // Engine settings stay with the engine (ADR 0013): no model or sampling unless the chat sets them.
        listOf("model", "temperature", "top_p", "max_output_tokens", "previous_response_id").forEach { assertFalse(it, first.has(it)) }
        val later = responsesRequestBody(config, "resp_1", turn)
        assertEquals("resp_1", later.getString("previous_response_id"))
        listOf("instructions", "tools").forEach { assertFalse(it, later.has(it)) }
        assertEquals(1, later.getJSONArray("input").length())
    }

    @Test fun `every tool call of a reply gets its result in one request`() {
        val requests = mutableListOf<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/responses") { exchange ->
                requests += JSONObject(exchange.requestBody.readBytes().decodeToString())
                val output = if (requests.size == 1) (1..2).joinToString(",", "[", "]") { """{"type":"function_call","call_id":"c$it","name":"show_chart","arguments":"{}"}""" }
                    else """[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Yes"}]}]"""
                val stream = "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r${requests.size}\",\"status\":\"completed\",\"output\":$output}}\n\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }
        val endpoint = ResponsesEndpoint(RemoteCredentials("http://127.0.0.1:${server.address.port}", "token") { it }, label = "Server", modelName = null)
        try {
            runBlocking {
                val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "", tools = "[]"))
                val reply = session.sendUserMessageDetailed("Two charts")
                assertEquals("c2", JSONObject(reply.moreToolCalls.single()).getString("id"))
                session.sendToolResultsDetailed(listOf("c1" to "{}", "c2" to "{}"))
            }
        } finally {
            server.stop(0)
        }
        assertTrue("the app asks for several calls when it opens the chat", requests[0].getBoolean("parallel_tool_calls"))
        val results = requests[1].getJSONArray("input")
        assertEquals(listOf("c1", "c2"), (0 until results.length()).map { results.getJSONObject(it).getString("call_id") })
    }

    @Test fun `after a kept tool result the next message opens the chat again with the whole chat`() {
        val requests = mutableListOf<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/responses") { exchange ->
                requests += JSONObject(exchange.requestBody.readBytes().decodeToString())
                val output = if (requests.size == 1) """[{"type":"function_call","call_id":"c1","name":"show_chart","arguments":"{}"}]"""
                    else """[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Yes"}]}]"""
                val stream = "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r${requests.size}\",\"status\":\"completed\",\"output\":$output}}\n\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }
        val endpoint = ResponsesEndpoint(RemoteCredentials("http://127.0.0.1:${server.address.port}", "token") { it }, label = "Server", modelName = null)
        try {
            runBlocking {
                val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "", tools = "[]"))
                session.sendUserMessageDetailed("Chart my spending")
                session.keepToolResults(listOf("c1" to "{}"))
                session.sendUserMessageDetailed("Now as a pie")
                session.sendUserMessageDetailed("Thanks")
            }
        } finally {
            server.stop(0)
        }
        assertEquals(listOf("", "", "r2"), requests.map { it.optString("previous_response_id") })
        val reopened = requests[1].getJSONArray("input").let { items -> (0 until items.length()).map(items::getJSONObject) }
        assertEquals(listOf("message", "function_call", "function_call_output", "message"), reopened.map { it.optString("type", "message") })
        assertTrue("Now as a pie" in reopened.last().toString())
    }

    @Test fun `an empty reply after a tool result ends the turn but an empty first reply is an error`() {
        val empty = JSONObject().put("output", org.json.JSONArray())
        assertTrue(AssistantDirectiveParser.parse(responseDirective(empty, "", nativeTools = true, afterToolResult = true)) is AssistantModelDirective.Final)
        assertTrue(runCatching { responseDirective(empty, "", nativeTools = true, afterToolResult = false) }.isFailure)
        assertEquals("plain", responseDirective(empty, "plain", nativeTools = false, afterToolResult = false))
    }

    @Test fun `a native reply becomes the same directive as a json reply`() {
        val response = JSONObject().put("output", org.json.JSONArray()
            .put(JSONObject().put("type", "function_call").put("call_id", "c1").put("name", "add_expense").put("arguments", "{\"amount\":12.5,\"category\":\"Food\"}")))
        val call = AssistantDirectiveParser.parse(responsesFunctionCall(response)!!) as AssistantModelDirective.ToolCall
        assertEquals("c1", call.id)
        assertEquals(12.5, call.arguments.getDouble("amount"), 0.0)
        assertEquals(null, responsesFunctionCall(JSONObject().put("output", org.json.JSONArray())))
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective("How much was it?")) is AssistantModelDirective.Clarification)
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective("You spent 12.50.")) is AssistantModelDirective.Final)
    }

    @Test fun `the status of a finished response tells whether it is complete`() {
        assertTrue(send("incomplete", "Milk 2.40").getOrThrow().cutOff)
        assertFalse(send("completed", "Milk 2.40").getOrThrow().cutOff)
    }

    /** A card that a tool prepared must not be lost with the words that did not fit. */
    @Test fun `a cut off without text after a tool keeps the turn`() {
        val text = responseDirective(org.json.JSONObject("""{"output":[]}"""), "", nativeTools = true, afterToolResult = true, cutOff = true)
        assertTrue(text, AssistantDirectiveParser.parse(text) is AssistantModelDirective.Final)
    }

    @Test fun `a cut off without any text is an error`() {
        assertTrue(send("incomplete", "").exceptionOrNull()!!.message!!.contains("length limit"))
    }

    @Test fun `a tool request written as text runs and its result goes back as a message`() = runBlocking {
        val replies = ArrayDeque(listOf(
            """{"type":"tool_call","id":"3","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}""",
            "Here is your spending."
        ))
        val bodies = mutableListOf<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/responses") { exchange ->
                bodies += JSONObject(exchange.requestBody.readBytes().decodeToString())
                val content = JSONArray().put(JSONObject().put("type", "output_text").put("text", replies.removeFirst()))
                val response = JSONObject().put("id", "r${bodies.size}").put("output", JSONArray().put(JSONObject().put("type", "message").put("content", content)))
                val stream = "data: ${JSONObject().put("type", "response.completed").put("response", response)}\n\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }
        try {
            val endpoint = ResponsesEndpoint(RemoteCredentials("http://127.0.0.1:${server.address.port}", "token") { it }, label = "Nimbus AI", modelName = null)
            val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), null, AssistantToolSet.CORE)
            val runner = AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 5, 4_000, AssistantToolSet.CORE)
            val outcome = runner.run(ResponsesSession(endpoint, config), "How much did I spend?", "How much did I spend?", "c")
            assertEquals("Here is your spending.", (outcome as AssistantTurnOutcome.Answer).text)
            // The engine made no call, and refuses a function_call_output without one.
            val result = bodies.last().getJSONArray("input").getJSONObject(0)
            assertEquals("user", result.getString("role"))
            assertTrue(result.toString(), result.toString().contains("tool_result"))
        } finally {
            server.stop(0)
        }
    }
}
