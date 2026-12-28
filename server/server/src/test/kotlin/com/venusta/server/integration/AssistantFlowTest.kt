package com.venusta.server.integration

import com.sun.net.httpserver.HttpServer
import com.venusta.server.auth.TokenResponse
import com.venusta.server.inference.EngineSettings
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A chat from the phone through the server to the model engine. A small stand-in plays the engine. */
internal class AssistantFlowTest : RealServer() {
    private val asked = CopyOnWriteArrayList<JsonObject>()
    @Volatile private var modelStatus = "loaded"
    @Volatile private var loadFailed = false
    @Volatile private var finishes = true
    private val engine = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/models") { exchange ->
            val body = """{"data":[{"id":"${EngineSettings().activeModel}","status":{"value":"$modelStatus"${if (loadFailed) ""","exit_code":1,"failed":true""" else ""}}}]}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) }
        }
        createContext("/models/load") { exchange -> modelStatus = "loading"; loadFailed = false; exchange.sendResponseHeaders(200, 2); exchange.responseBody.use { it.write("{}".toByteArray()) } }
        createContext("/v1/responses") { exchange ->
            asked += Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
            val answer = """{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Answer ${asked.size}"}]}"""
            val lines = listOfNotNull(
                """{"type":"response.reasoning_text.delta","delta":"private thought"}""",
                """{"type":"response.output_text.delta","delta":"Answer"}""",
                """{"type":"response.completed","response":{"id":"engine-1","output":[$answer],"usage":{"input_tokens":50,"output_tokens":5}}}""".takeIf { finishes }
            )
            exchange.sendResponseHeaders(200, 0); exchange.responseBody.use { out -> lines.forEach { out.write("data: $it\n\n".toByteArray()) } }
        }
        start()
    }
    private val engineUrl = "http://127.0.0.1:${engine.address.port}"

    @AfterTest fun stop() = engine.stop(0)

    private fun Browser.ask(token: TokenResponse, text: String, previous: String? = null, status: Int = 200): String =
        send("POST", "/v1/responses", buildJsonObject {
            if (previous == null) put("instructions", "Rules") else put("previous_response_id", previous)
            put("input", text)
        }.toString(), token, status)

    private fun responseId(answer: String) = Regex("resp_[0-9a-f]{32}").find(answer)!!.value

    @Test fun `a chat goes on from its last answer and the model sees all of it`() = server(engineUrl = engineUrl) { client ->
        val asha = client.register("asha")
        val first = client.ask(asha, "hi")
        assertTrue("Answer" in first, "got: $first")
        assertFalse("private thought" in first || "engine-1" in first)
        client.ask(asha, "and now?", previous = responseId(first))
        val sent = asked.last()["input"]!!.jsonArray.toString()
        assertEquals(listOf("hi", "Answer 1", "and now?"), listOf("hi", "Answer 1", "and now?").sortedBy { sent.indexOf("\"$it\"").also { at -> assertTrue(at >= 0, sent) } })
    }

    @Test fun `another user cannot continue or delete the chat`() = server(engineUrl = engineUrl) { client ->
        val asha = client.register("asha"); val ben = client.register("ben")
        val id = responseId(client.ask(asha, "hi"))
        client.ask(ben, "what did I ask?", previous = id, status = 404)
        client.send("DELETE", "/v1/responses/$id", null, ben, 404)
        client.send("DELETE", "/v1/responses/$id", null, asha, 200)
        client.ask(asha, "still there?", previous = id, status = 404)
    }

    @Test fun `an answer that broke off leaves no chat behind`() = server(engineUrl = engineUrl) { client ->
        val asha = client.register("asha")
        finishes = false
        // More tries than one user may have chats open.
        repeat(5) { client.ask(asha, "hi") }
        finishes = true
        client.ask(asha, "hi")
    }

    @Test fun `a stopped model is started and the phone is told to wait`() = server(engineUrl = engineUrl) { client ->
        modelStatus = "unloaded"
        val answer = client.ask(client.register("asha"), "hi", status = 503)
        assertTrue("INFERENCE_UNAVAILABLE" in answer)
        assertEquals("loading", modelStatus)
    }

    @Test fun `a model that could not load is reported and tried again`() = server(engineUrl = engineUrl) { client ->
        val asha = client.register("asha")
        fun status() = Json.parseToJsonElement(client.send("GET", "/v1/inference/status", null, asha, 200)).jsonObject.let { "${it["ready"]} ${it["loadFailed"]}" }
        modelStatus = "unloaded"; loadFailed = true
        assertEquals("false true", status())
        assertEquals("false false", status(), "a new try is running")
        modelStatus = "loaded"
        assertEquals("true false", status())
    }

    @Test fun `without an engine the phone gets a clear answer`() = server { client ->
        assertTrue("INFERENCE_UNAVAILABLE" in client.ask(client.register("asha"), "hi", status = 503))
    }
}
