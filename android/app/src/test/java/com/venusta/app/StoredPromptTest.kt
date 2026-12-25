package com.venusta.app

import com.sun.net.httpserver.HttpServer
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** After an update the assistant uses the new default prompt, and a tool request written as text still runs. */
class StoredPromptTest {
    /** The default prompt that 1.3.0 stored with the settings. */
    private val storedBy130 = FinanceAssistantTools.systemPrompt().lines().joinToString("\n") { line ->
        if (!line.startsWith("find_activity(")) line
        else "find_activity(period?,start?,end?,kind?,category?,account?,text?,group_by?): past entries and totals; text matches words or an exact amount. " +
            "period=THIS_MONTH|LAST_MONTH|LAST_30_DAYS|THIS_YEAR. kind=spending|income|transfer|loan|investment. group_by=category|account|month."
    }

    @Test
    fun aDefaultStoredByAnEarlierVersionIsNotTheUsersOwnPrompt() {
        assertFalse(storedBy130 == FinanceAssistantTools.systemPrompt())
        assertEquals(null, FinanceAssistantSettingsStore.editedPrompt(storedBy130))
        assertEquals(null, FinanceAssistantSettingsStore.editedPrompt(FinanceAssistantTools.systemPrompt()))
        assertEquals(null, FinanceAssistantSettingsStore.editedPrompt(null))
        assertEquals(null, FinanceAssistantSettingsStore.editedPrompt(" "))
    }

    @Test
    fun anEditedPromptIsKept() {
        val edited = "$storedBy130\nAlways answer in German."
        assertEquals(edited, FinanceAssistantSettingsStore.editedPrompt(edited))
    }

    @Test
    fun aDirectiveWrittenAsTextIsReadAsTheDirective() {
        val call = """{"type":"tool_call","id":"3","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}"""
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective(call)) is AssistantModelDirective.ToolCall)
        assertEquals(AssistantModelDirective.Final("Hello"), AssistantDirectiveParser.parse(nativeTextDirective("""{"type":"final","message":"Hello"}""")))
        assertEquals(AssistantModelDirective.Final("{braces} are fine."), AssistantDirectiveParser.parse(nativeTextDirective("{braces} are fine.")))
    }

    @Test
    fun aToolRequestWrittenAsTextRunsAndItsResultGoesBackAsAMessage() = runBlocking {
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
            val config = assistantNativeSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), null, AssistantToolSet.CORE)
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
