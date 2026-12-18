package com.venusta.server

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The server stops the model worker after the idle time, so the engine holds no GPU memory. */
class InferenceIdleUnloadTest {
    private val unloaded = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var status = "loaded"
    private val engine = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/models/unload") { exchange ->
            unloaded += exchange.requestBody.readBytes().decodeToString()
            status = "unloaded"
            exchange.sendResponseHeaders(200, 2); exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        createContext("/models") { exchange ->
            val body = """{"data":[{"id":"gemma","status":{"value":"$status"}}]}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) }
        }
        createContext("/v1/responses") { exchange ->
            exchange.sendResponseHeaders(200, 0); exchange.responseBody.use { it.write("data: {}\n\n".toByteArray()) }
        }
        start()
    }
    private var now = 0L
    private val upstream = OpenAiResponsesUpstream("http://127.0.0.1:${engine.address.port}", clock = { now })

    @AfterTest fun stop() = engine.stop(0)

    @Test
    fun anIdleModelIsUnloadedAfterTheIdleTime() {
        now = 119_000
        assertEquals(emptyList(), upstream.unloadIdle(120))
        now = 120_000
        assertEquals(listOf("gemma"), upstream.unloadIdle(120))
        assertTrue(unloaded.single().contains("\"gemma\""))
        // Already stopped: nothing more to do.
        assertEquals(emptyList(), upstream.unloadIdle(120))
    }

    @Test
    fun aModelIsNotUnloadedWhileAnAnswerIsStreaming() {
        val stream = upstream.open("{}")
        now = 600_000
        assertEquals(emptyList(), upstream.unloadIdle(120))
        stream.close()
        // The idle time counts from the end of the answer.
        now = 719_000
        assertEquals(emptyList(), upstream.unloadIdle(120))
        now = 720_000
        assertEquals(listOf("gemma"), upstream.unloadIdle(120))
    }

    @Test
    fun zeroKeepsTheModelLoaded() {
        now = 10_000_000
        assertEquals(emptyList(), upstream.unloadIdle(0))
        assertTrue(unloaded.isEmpty())
    }
}
