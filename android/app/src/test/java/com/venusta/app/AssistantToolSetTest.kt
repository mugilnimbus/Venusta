package com.venusta.app

import com.venusta.app.eval.EvalLedger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's model gets the core tools; the server's model gets every tool. */
class AssistantToolSetTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })

    @Test
    fun theCorePromptLeavesOutServerOnlyToolsAndSaysWhereTheyAre() {
        val core = FinanceAssistantTools.systemPrompt(AssistantToolSet.CORE)
        FinanceAssistantTools.SERVER_ONLY_TOOLS.forEach { assertFalse(it, core.contains("$it(")) }
        assertTrue(core.contains("add_expense("))
        assertTrue(core.contains("find_activity("))
        assertTrue(core.contains("the server assistant or the app can do it"))
        assertTrue(core.length < FinanceAssistantTools.systemPrompt().length)
    }

    @Test
    fun theReplySchemaAllowsTheThreeReplyTypesAndOnlyTheToolsOfTheSet() {
        fun branches(set: AssistantToolSet) = JSONObject(FinanceAssistantTools.replySchema(set)).getJSONArray("anyOf")
        fun toolNames(set: AssistantToolSet): Set<String> {
            val names = branches(set).getJSONObject(0).getJSONObject("properties").getJSONObject("name").getJSONArray("enum")
            return (0 until names.length()).map { names.getString(it) }.toSet()
        }
        val full = branches(AssistantToolSet.FULL)
        assertEquals(listOf("tool_call", "final", "clarification"),
            (0 until full.length()).map { full.getJSONObject(it).getJSONObject("properties").getJSONObject("type").getString("const") })
        assertEquals(FinanceAssistantTools.TOOL_NAMES, toolNames(AssistantToolSet.FULL))
        assertEquals(FinanceAssistantTools.TOOL_NAMES - FinanceAssistantTools.SERVER_ONLY_TOOLS, toolNames(AssistantToolSet.CORE))
        // The model writes the properties in this order: the type first, then the tool's name before its arguments.
        assertTrue(FinanceAssistantTools.replySchema(AssistantToolSet.FULL).indexOf("\"name\"") <
            FinanceAssistantTools.replySchema(AssistantToolSet.FULL).indexOf("\"arguments\""))
        // A reply of the schema's shape is one the app reads.
        assertTrue(AssistantDirectiveParser.parse("""{"type":"tool_call","id":"1","name":"add_expense","arguments":{}}""") is AssistantModelDirective.ToolCall)
    }

    @Test
    fun withTheReplySchemaThePromptDoesNotAskForJson() {
        val withSchema = assistantSystemPrompt(FinanceAssistantSettings(), null)
        assertFalse(withSchema.contains("JSON"))
        assertFalse(withSchema.contains("{\"type\""))
        assertTrue(withSchema.startsWith("You are Venusta's finance assistant.\n"))
        assertTrue(withSchema.contains("add_expense("))
        // Without the schema, nothing else holds the shape, so the prompt keeps it.
        val withoutSchema = assistantSystemPrompt(FinanceAssistantSettings(enableResponseFormat = false), null)
        assertTrue(withoutSchema.contains("ONE JSON object"))
        assertTrue(withoutSchema.contains("{\"type\":\"tool_call\""))
    }

    @Test
    fun theToolServerOffersEveryToolOnceWithAnArgumentSchema() {
        val full = AssistantToolServer(tools).listTools(AssistantToolSet.FULL)
        assertEquals(FinanceAssistantTools.TOOL_NAMES.toSet(), full.map { it.name }.toSet())
        assertEquals(full.size, full.map { it.name }.toSet().size)
        full.forEach { tool ->
            val schema = JSONObject(tool.inputSchema)
            assertEquals(tool.name, "object", schema.getString("type"))
            assertFalse(tool.name, schema.getBoolean("additionalProperties"))
            val required = schema.getJSONArray("required")
            (0 until required.length()).forEach { assertTrue(tool.name, schema.getJSONObject("properties").has(required.getString(it))) }
        }
        val core = AssistantToolServer(tools).listTools(AssistantToolSet.CORE).map { it.name }
        assertEquals(FinanceAssistantTools.TOOL_NAMES - FinanceAssistantTools.SERVER_ONLY_TOOLS, core.toSet())
    }

    @Test
    fun aServerSessionHasAShortPromptTheToolsAndTheOverviewAsItsFirstMessage() {
        val settings = FinanceAssistantSettings()
        val config = assistantNativeSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = "old", responseSchema = "{}"), settings, "Cash EUR 80.00")
        FinanceAssistantTools.TOOL_NAMES.forEach { assertFalse(it, config.systemPrompt.contains("$it(")) }
        assertFalse(config.systemPrompt.contains("JSON"))
        assertFalse(config.systemPrompt.contains("Cash EUR 80.00"))
        assertEquals("Ledger overview (background facts, not a request):\nCash EUR 80.00", config.contextMessage)
        assertEquals(null, config.responseSchema)
        val tools = org.json.JSONArray(config.tools!!)
        assertEquals(FinanceAssistantTools.TOOL_NAMES.size, tools.length())
        assertEquals("function", tools.getJSONObject(0).getString("type"))
        assertEquals("object", tools.getJSONObject(0).getJSONObject("parameters").getString("type"))
        assertTrue(config.tools!!.length < 32_000)
    }

    @Test
    fun aPhoneSessionHasTheCoreToolsAndSaysWhereChangesAreMade() {
        val config = assistantNativeSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), null, AssistantToolSet.CORE)
        val names = org.json.JSONArray(config.tools!!).let { tools -> (0 until tools.length()).map { tools.getJSONObject(it).getString("name") } }
        assertEquals(FinanceAssistantTools.TOOL_NAMES - FinanceAssistantTools.SERVER_ONLY_TOOLS, names.toSet())
        assertFalse(config.systemPrompt.contains("To change or remove a saved entry"))
        assertTrue(config.systemPrompt.contains("On this phone you add entries and look things up"))
        assertEquals(null, config.contextMessage)
    }

    @Test
    fun theFirstRequestOpensTheChatAndLaterRequestsSendOnlyNewInput() {
        val config = assistantNativeSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), "Cash EUR 80.00")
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

    @Test
    fun anEmptyReplyAfterAToolResultEndsTheTurnButAnEmptyFirstReplyIsAnError() {
        val empty = JSONObject().put("output", org.json.JSONArray())
        assertTrue(AssistantDirectiveParser.parse(responseDirective(empty, "", nativeTools = true, afterToolResult = true)) is AssistantModelDirective.Final)
        assertTrue(runCatching { responseDirective(empty, "", nativeTools = true, afterToolResult = false) }.isFailure)
        assertEquals("plain", responseDirective(empty, "plain", nativeTools = false, afterToolResult = false))
    }

    @Test
    fun aNativeReplyBecomesTheSameDirectiveAsAJsonReply() {
        val response = JSONObject().put("output", org.json.JSONArray()
            .put(JSONObject().put("type", "function_call").put("call_id", "c1").put("name", "add_expense").put("arguments", "{\"amount\":12.5,\"category\":\"Food\"}")))
        val call = AssistantDirectiveParser.parse(responsesFunctionCall(response)!!) as AssistantModelDirective.ToolCall
        assertEquals("c1", call.id)
        assertEquals(12.5, call.arguments.getDouble("amount"), 0.0)
        assertEquals(null, responsesFunctionCall(JSONObject().put("output", org.json.JSONArray())))
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective("How much was it?")) is AssistantModelDirective.Clarification)
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective("You spent 12.50.")) is AssistantModelDirective.Final)
    }

    @Test
    fun theFullPromptIsTheDefault() {
        assertEquals(FinanceAssistantTools.systemPrompt(), FinanceAssistantTools.systemPrompt(AssistantToolSet.FULL))
    }

    @Test
    fun aServerOnlyToolCalledOnThePhoneEndsTheTurnWithAnAnswer() {
        val result = JSONObject(tools.execute("c", "delete_entry", JSONObject().put("ref", "personal:x"), AssistantToolSet.CORE).resultJson)
        assertEquals("NOT_ON_THIS_PHONE", result.getJSONObject("error").getString("code"))
        assertFalse(result.getBoolean("retryable"))
    }

    @Test
    fun coreToolsStillWorkOnThePhone() {
        val result = JSONObject(tools.execute("c", "add_expense", JSONObject().put("amount", 12).put("category", "Food").put("account", "Cash"), AssistantToolSet.CORE).resultJson)
        assertEquals("OK", result.getString("status"))
    }

    @Test
    fun theSessionPromptFollowsTheToolSetUnlessTheUserEditedIt() {
        val settings = FinanceAssistantSettings()
        assertFalse(assistantSystemPrompt(settings, null, AssistantToolSet.CORE).contains("delete_entry("))
        assertTrue(assistantSystemPrompt(settings, null, AssistantToolSet.FULL).contains("delete_entry("))
        val edited = settings.copy(systemPrompt = "My own prompt with delete_entry(ref)")
        assertTrue(assistantSystemPrompt(edited, null, AssistantToolSet.CORE).startsWith("My own prompt"))
    }
}
