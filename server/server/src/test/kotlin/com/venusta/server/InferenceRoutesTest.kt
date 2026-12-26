package com.venusta.server

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InferenceRoutesTest {
    @Test
    fun standardResponsesRequestOpensAChatWithToolsAndContext() {
        val body = buildJsonObject {
            put("instructions", "Rules")
            put("tools", buildJsonArray { add(buildJsonObject { put("type", "function"); put("name", "add_expense"); put("parameters", buildJsonObject { put("type", "object") }) }) })
            put("input", buildJsonArray { add(userInputItem("Ledger overview")); add(userInputItem("How much this month?")) })
        }
        val opening = openingFromResponsesRequest(body)
        val open = opening.request
        val turn = opening.input
        assertTrue(opening.history.isEmpty())
        assertEquals("Rules", open.systemPrompt)
        assertEquals("Ledger overview", open.contextMessage)
        assertTrue(open.tools!!.contains("add_expense"))
        assertEquals("How much this month?", turn.jsonArray.single().jsonObject["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
        assertFailsWith<IllegalArgumentException> { openingFromResponsesRequest(buildJsonObject { put("input", "hi") }) }
    }

    @Test
    fun anOpeningRequestCarriesTheEarlierChatAsExchanges() {
        val assistant = buildJsonObject {
            put("type", "message"); put("role", "assistant")
            put("content", buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", "Lunch saved") }) })
        }
        val call = buildJsonObject { put("type", "function_call"); put("call_id", "c1"); put("name", "list_accounts"); put("arguments", "{}"); put("id", "fc_1") }
        val result = buildJsonObject { put("type", "function_call_output"); put("call_id", "c1"); put("output", "{\"accounts\":2}") }
        val body = buildJsonObject {
            put("instructions", "Rules")
            put("input", buildJsonArray {
                add(userInputItem("Ledger overview")); add(userInputItem("Lunch 12")); add(assistant)
                add(userInputItem("How many accounts?")); add(call); add(result); add(userInputItem("And now?"))
            })
        }
        val opening = openingFromResponsesRequest(body)
        assertEquals("Ledger overview", opening.request.contextMessage)
        assertEquals(3, opening.history.size)
        assertEquals("And now?", opening.input.jsonArray.single().jsonObject["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
        // A reply with no user message before it has no exchange to join.
        assertFailsWith<IllegalArgumentException> { carriedExchanges(listOf(assistant)) }
        val exchanges = carriedExchanges(listOf(userInputItem("Lunch 12"), assistant, userInputItem("How many accounts?"), call, result))
        assertEquals(3, exchanges.size)
        assertEquals(listOf(2, 2, 1), exchanges.map { it.size })
        assertFalse(exchanges[1][1].jsonObject.containsKey("id"))

        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(UUID.randomUUID(), request(), "gemma-4-e2b-it")
        registry.seed(session, exchanges)
        assertEquals(3, session.history.size)
    }

    @Test
    fun previousResponseIdFindsOnlyTheNewestResponseOfTheOwnersChat() {
        val owner = UUID.randomUUID()
        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(owner, request(), "gemma-4-e2b-it")
        registry.rememberResponse(session, "resp_1")
        assertEquals(session.id, registry.sessionForResponse(owner, "resp_1"))
        assertEquals(null, registry.sessionForResponse(UUID.randomUUID(), "resp_1"))
        registry.rememberResponse(session, "resp_2")
        assertEquals(null, registry.sessionForResponse(owner, "resp_1"))
        registry.close(owner, session.id)
        assertEquals(null, registry.sessionForResponse(owner, "resp_2"))
    }

    private val owner = UUID.fromString("00000000-0000-0000-0000-000000000011")
    private val otherOwner = UUID.fromString("00000000-0000-0000-0000-000000000012")

    private fun numbered(number: Int) = request().copy(sessionId = "00000000-0000-0000-0000-0000000001%02d".format(number))

    @Test
    fun aNewChatClosesTheLongestUnusedOneInsteadOfBeingRefused() {
        var now = 1_000L
        val registry = InferenceSessionRegistry(60_000, 3) { now }
        val chats = (1..3).map { number -> now += 10; registry.open(owner, numbered(number), "gemma-4-e2b-it").also { registry.rememberResponse(it, "resp_$number") } }
        registry.open(otherOwner, numbered(9), "gemma-4-e2b-it").also { registry.rememberResponse(it, "resp_9") }
        now += 10
        registry.open(owner, numbered(4), "gemma-4-e2b-it")
        assertEquals(null, registry.sessionForResponse(owner, "resp_1"))
        assertEquals(chats[1].id, registry.sessionForResponse(owner, "resp_2"))
        assertEquals(numbered(9).sessionId, registry.sessionForResponse(otherOwner, "resp_9"))
    }

    @Test
    fun aChatThatIsAnsweringIsNeverClosedForANewOne() {
        val registry = InferenceSessionRegistry(60_000, 2)
        val chats = (1..2).map { registry.open(owner, numbered(it), "gemma-4-e2b-it") }
        registry.begin(owner, chats[0].id, JsonPrimitive("hello"))
        registry.open(owner, numbered(3), "gemma-4-e2b-it")
        registry.begin(owner, numbered(3).sessionId, JsonPrimitive("hello"))
        assertFailsWith<IllegalArgumentException> { registry.open(owner, numbered(4), "gemma-4-e2b-it") }
        assertFailsWith<IllegalArgumentException> { registry.begin(owner, chats[1].id, JsonPrimitive("hello")) }
    }

    @Test
    fun retainedSessionIsOwnerIsolatedAndSingleGeneration() {
        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(owner, request(), "gemma-4-e2b-it")
        val input = JsonPrimitive("hello")

        registry.begin(owner, session.id, input)
        assertFailsWith<IllegalArgumentException> { registry.begin(owner, session.id, input) }
        assertFailsWith<IllegalArgumentException> { registry.cancel(otherOwner, session.id) }

        registry.complete(session, input, listOf(JsonPrimitive("answer")), InferenceUsage(8, 4, 3, 11))
        val (_, history) = registry.begin(owner, session.id, JsonPrimitive("follow-up"))
        assertEquals(listOf(input, JsonPrimitive("answer"), JsonPrimitive("follow-up")), history)
        registry.fail(session)
    }

    @Test
    fun upstreamRequestUsesResponsesFormatWithoutServerToolsOrStorage() {
        val session = InferenceSessionRegistry(60_000, 3).open(owner, request(), "gemma-4-e2b-it")
        val body = buildUpstreamResponsesRequest(session, listOf(JsonPrimitive("hello")))

        assertEquals("gemma-4-e2b-it", body["model"]!!.jsonPrimitive.content)
        assertEquals("Short immutable prompt", body["instructions"]!!.jsonPrimitive.content)
        assertEquals(1, body["input"]!!.jsonArray.size)
        assertEquals(false, body["store"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(true, body["cache_prompt"]!!.jsonPrimitive.content.toBoolean())
        // Thinking is on by default: a thinking budget, and no reasoning effort of "none".
        assertFalse("reasoning" in body)
        assertTrue("reasoning_budget_tokens" in body)
        assertFalse("tools" in body)
        assertTrue(body["metadata"] is JsonObject)
    }

    @Test
    fun ownerRuntimeProfileOverridesPhoneInferenceLimits() {
        val runtime = InferenceRuntimeSettings(contextTokens = 16_384, maxOutputTokens = 768, reasoningEffort = "none")
        val phoneRequest = request().copy(contextTokens = 4_096, maxOutputTokens = 384)

        val session = InferenceSessionRegistry(60_000, 3).open(owner, phoneRequest, "gemma-4-e2b-it", runtime)

        assertEquals(16_384, session.contextTokens)
        assertEquals(768, session.maxOutputTokens)
        assertEquals("none", session.reasoningEffort)
    }

    @Test
    fun historyTrimsWholeExchangesAndTellsTheModel() {
        val runtime = InferenceRuntimeSettings(contextTokens = 512, maxOutputTokens = 64, reasoningEffort = "none")
        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(owner, request(), "gemma-4-e2b-it", runtime)
        fun user(text: String) = buildJsonObject {
            put("role", "user")
            put("content", buildJsonArray { add(buildJsonObject { put("type", "input_text"); put("text", text) }) })
        }
        // A reply with two output items must stay with its request.
        repeat(12) { turn ->
            val input = user("question $turn " + "x".repeat(200))
            registry.begin(owner, session.id, input)
            registry.complete(session, input, listOf(JsonPrimitive("answer $turn"), JsonPrimitive("extra $turn")), InferenceUsage(1, 0, 1, 2))
        }
        assertTrue(session.droppedExchanges > 0)
        assertTrue(session.history.all { it.size == 3 })
        assertTrue(session.history.sumOf { e -> e.sumOf { it.toString().length } } <= registry.availableHistoryCharacters(session) - CONTEXT_NOTE_RESERVE_CHARS)

        val (_, history) = registry.begin(owner, session.id, user("follow-up"))
        val first = history.first().jsonObject["content"]!!.jsonArray
        assertEquals(contextNote(session.droppedExchanges), first[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue(first[1].jsonObject["text"]!!.jsonPrimitive.content.startsWith("question"))
        assertEquals("follow-up", history.last().jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        registry.fail(session)
    }

    @Test
    fun historyKeepsAtMostTheExchangeLimit() {
        val runtime = InferenceRuntimeSettings(contextTokens = 16_384, maxOutputTokens = 768, reasoningEffort = "none")
        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(owner, request(), "gemma-4-e2b-it", runtime)
        repeat(MAX_HISTORY_EXCHANGES + 5) {
            val input = JsonPrimitive("q$it")
            registry.begin(owner, session.id, input)
            registry.complete(session, input, emptyList(), InferenceUsage(1, 0, 1, 2))
        }
        assertEquals(MAX_HISTORY_EXCHANGES, session.history.size)
        assertEquals(5, session.droppedExchanges)
        assertEquals(JsonPrimitive("q5"), session.history.first().first())
    }

    @Test
    fun thinkingHasItsOwnBudgetOnTopOfTheAnswerLimit() {
        val runtime = InferenceRuntimeSettings(contextTokens = 16_384, maxOutputTokens = 2_048, reasoningEffort = "auto", thinkingTokens = 1_024)
        // An answer limit over 1024 opened no session before.
        val session = InferenceSessionRegistry(60_000, 3).open(owner, request(), "gemma-4-e2b-it", runtime)
        val body = buildUpstreamResponsesRequest(session, listOf(JsonPrimitive("hello")))

        assertEquals(3_072, body["max_output_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(1_024, body["reasoning_budget_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(THINKING_BUDGET_MESSAGE, body["reasoning_budget_message"]!!.jsonPrimitive.content)
        assertFalse("reasoning" in body)
    }

    @Test
    fun withThinkingOffNoThinkingRoomIsKept() {
        val runtime = InferenceRuntimeSettings(contextTokens = 16_384, maxOutputTokens = 384, reasoningEffort = "none", thinkingTokens = 4_096)
        val session = InferenceSessionRegistry(60_000, 3).open(owner, request(), "gemma-4-e2b-it", runtime)
        val body = buildUpstreamResponsesRequest(session, listOf(JsonPrimitive("hello")))

        assertEquals(0, session.thinkingTokens)
        assertEquals(384, body["max_output_tokens"]!!.jsonPrimitive.content.toInt())
        assertFalse("reasoning_budget_tokens" in body)
    }

    @Test
    fun historyRoomFollowsTheEnginesOwnTokenCount() {
        val runtime = InferenceRuntimeSettings(contextTokens = 4_096, maxOutputTokens = 384, reasoningEffort = "auto", thinkingTokens = 1_024)
        val registry = InferenceSessionRegistry(60_000, 3)
        val session = registry.open(owner, request(), "gemma-4-e2b-it", runtime)
        val input = JsonPrimitive("12.40 3.10 55.00 " + "9.99 ".repeat(100))
        registry.begin(owner, session.id, input)
        val characters = session.systemPrompt.length + input.toString().length
        // Numbers: the engine counted one token for every 1.5 characters.
        registry.complete(session, input, listOf(JsonPrimitive("50.50")), InferenceUsage((characters / 1.5).toLong(), 0, 40, 0))

        assertEquals(1.5, session.charactersPerToken, 0.01)
        // The answer and the thinking budget are kept free: (4096 - 384 - 1024) tokens of 1.5 characters.
        assertEquals(((4_096 - 384 - 1_024) * session.charactersPerToken).toInt() - session.systemPrompt.length, registry.availableHistoryCharacters(session))
    }

    @Test
    fun theReplySchemaGoesToTheEngineAsResponseFormat() {
        val schema = """{"anyOf":[{"type":"object","properties":{"type":{"const":"final"},"message":{"type":"string"}}}]}"""
        val session = InferenceSessionRegistry(60_000, 3).open(owner, request().copy(responseSchema = schema), "gemma")
        val body = buildUpstreamResponsesRequest(session, listOf(JsonPrimitive("hello")))
        val format = body["response_format"]!!.jsonObject
        assertEquals("json_schema", format["type"]!!.jsonPrimitive.content)
        assertEquals(session.responseSchema, format["json_schema"]!!.jsonObject["schema"])
        // llama.cpp's Responses endpoint ignores text.format, so it is not sent.
        assertFalse("text" in body)
    }

    @Test
    fun withoutASchemaTheEngineIsAskedForAJsonObjectAndWithTheFormatOffForNothing() {
        val plain = buildUpstreamResponsesRequest(InferenceSessionRegistry(60_000, 3).open(owner, request(), "gemma"), listOf(JsonPrimitive("hi")))
        assertEquals("json_object", plain["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val off = InferenceSessionRegistry(60_000, 3).open(owner, request().copy(responseFormat = false, responseSchema = "{}"), "gemma")
        assertEquals(null, off.responseSchema)
        assertFalse("response_format" in buildUpstreamResponsesRequest(off, listOf(JsonPrimitive("hi"))))
    }

    @Test
    fun aReplySchemaThatIsNotOneJsonObjectOrIsTooLargeIsRefused() {
        val registry = InferenceSessionRegistry(60_000, 3)
        assertFailsWith<IllegalArgumentException> { registry.open(owner, request().copy(responseSchema = "[1]"), "gemma") }
        assertFailsWith<IllegalArgumentException> { registry.open(owner, request().copy(responseSchema = "not json"), "gemma") }
        assertFailsWith<IllegalArgumentException> {
            registry.open(owner, request().copy(responseSchema = """{"description":"${"x".repeat(32_000)}"}"""), "gemma")
        }
    }

    @Test
    fun aSessionWithToolsSendsThemWithEveryRequestAndNoReplySchema() {
        val tools = """[{"type":"function","name":"add_expense","description":"Money spent.","parameters":{"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]},"extra":1}]"""
        val session = InferenceSessionRegistry(60_000, 3).open(owner,
            request().copy(responseSchema = """{"anyOf":[]}""", tools = tools, contextMessage = "Ledger overview: Cash 80.00"), "gemma")
        val body = buildUpstreamResponsesRequest(session, emptyList())
        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("add_expense", tool["name"]!!.jsonPrimitive.content)
        assertEquals(null, tool["extra"])
        assertEquals("auto", body["tool_choice"]!!.jsonPrimitive.content)
        assertEquals(null, body["response_format"])
    }

    @Test
    fun theContextMessageComesFirstAndToolResultsFollowTheirCall() {
        val registry = InferenceSessionRegistry(60_000, 3)
        val tools = """[{"type":"function","name":"find_activity","parameters":{"type":"object","properties":{}}}]"""
        val session = registry.open(owner, request().copy(tools = tools, contextMessage = "Ledger overview: Cash 80.00"), "gemma")
        val (_, first) = registry.begin(owner, session.id, userInputItem("How much on food?"))
        assertEquals("Ledger overview: Cash 80.00", first[0].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        val call = buildJsonObject { put("type", "function_call"); put("id", "fc_1"); put("status", "completed"); put("call_id", "c1"); put("name", "find_activity"); put("arguments", "{}") }
        registry.complete(session, first.last(), listOf(call), InferenceUsage())
        val result = toolOutputInput(buildJsonArray { add(buildJsonObject { put("type", "function_call_output"); put("call_id", "c1"); put("output", "{\"status\":\"OK\"}") }) })!!
        val (_, second) = registry.begin(owner, session.id, result)
        // The stored call keeps only what the engine needs; the result follows it.
        assertEquals(setOf("type", "call_id", "name", "arguments"), second[2].jsonObject.keys)
        assertEquals("function_call_output", second[3].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun toolResultsAndBadToolsAreRefused() {
        val registry = InferenceSessionRegistry(60_000, 3)
        val plain = registry.open(owner, request(), "gemma")
        val result = buildJsonObject { put("type", "function_call_output"); put("call_id", "c1"); put("output", "{}") }
        assertFailsWith<IllegalArgumentException> { registry.begin(owner, plain.id, result) }
        assertFailsWith<IllegalArgumentException> { parseSessionTools("""[{"type":"function","name":"a b","parameters":{}}]""") }
        assertFailsWith<IllegalArgumentException> { parseSessionTools("""[{"type":"function","name":"a","parameters":{}},{"type":"function","name":"a","parameters":{}}]""") }
        assertFailsWith<IllegalArgumentException> { parseSessionTools("""{"type":"function"}""") }
    }

    private fun request() = InferenceSessionOpenRequest(
        sessionId = "00000000-0000-0000-0000-000000000021",
        systemPrompt = "Short immutable prompt"
    )
}
