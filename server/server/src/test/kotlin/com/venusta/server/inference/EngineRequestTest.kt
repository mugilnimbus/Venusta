package com.venusta.server.inference

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class EngineRequestTest {
    private fun request(open: InferenceSessionOpenRequest = InferenceSessionOpenRequest(UUID.randomUUID().toString(), "Rules"), settings: EngineSettings = EngineSettings()) =
        engineRequest(InferenceSessionRegistry(60_000, 3).open(UUID.randomUUID(), open, settings), listOf(userInputItem("hello")))
    private val plain = InferenceSessionOpenRequest(UUID.randomUUID().toString(), "Rules")
    private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.content.toInt()

    @Test fun `the engine gets the rules and the chat, streams the answer and stores nothing`() {
        val body = request()
        assertEquals("Rules", body.text("instructions"))
        assertEquals(1, body["input"]!!.jsonArray.size)
        assertEquals("true", body.text("stream")); assertEquals("false", body.text("store"))
    }

    @Test fun `the owner's settings decide the model and the limits`() {
        val body = request(settings = EngineSettings(activeModel = "gemma", maxOutputTokens = 768, temperature = 0.5, reasoningEffort = "none"))
        assertEquals("gemma", body.text("model")); assertEquals(768, body.number("max_output_tokens")); assertEquals("0.5", body.text("temperature"))
    }

    @Test fun `a reply holds several tool calls only when the app asked for that`() {
        val tools = """[{"type":"function","name":"find","parameters":{"type":"object"}}]"""
        assertEquals("false", request(plain.copy(tools = tools)).text("parallel_tool_calls"))
        assertEquals("true", request(plain.copy(tools = tools, parallelToolCalls = true)).text("parallel_tool_calls"))
    }

    @Test fun `thinking has its own budget on top of the answer`() {
        val body = request(settings = EngineSettings(maxOutputTokens = 2_048, thinkingTokens = 1_024))
        assertEquals(3_072, body.number("max_output_tokens")); assertEquals(1_024, body.number("reasoning_budget_tokens"))
        assertFalse("reasoning" in body)
    }

    @Test fun `without thinking the engine is told so`() {
        val body = request(settings = EngineSettings(maxOutputTokens = 384, reasoningEffort = "none"))
        assertEquals("none", body["reasoning"]!!.jsonObject.text("effort"))
        assertFalse("reasoning_budget_tokens" in body)
    }

    @Test fun `the reply shape is the schema, any JSON object, or free text`() {
        val schema = request(plain.copy(responseSchema = """{"type":"object"}"""))["response_format"]!!.jsonObject
        assertEquals("""{"type":"object"}""", schema["json_schema"]!!.jsonObject["schema"].toString())
        assertEquals("json_object", request(plain)["response_format"]!!.jsonObject.text("type"))
        assertFalse("response_format" in request(plain.copy(responseFormat = false, responseSchema = "{}")))
    }

    @Test fun `with tools the engine gets them and no reply shape`() {
        val body = request(plain.copy(responseSchema = "{}", tools = """[{"type":"function","name":"add_expense","parameters":{"type":"object"}}]"""))
        assertEquals("add_expense", body["tools"]!!.jsonArray.single().jsonObject.text("name"))
        assertFalse("response_format" in body)
    }
}
