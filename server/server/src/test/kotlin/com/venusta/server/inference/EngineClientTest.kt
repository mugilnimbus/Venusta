package com.venusta.server.inference

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Against a small stand-in for the engine's own web interface. */
class EngineClientTest {
    private val unloaded = Collections.synchronizedList(mutableListOf<String>())
    private val loaded = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var status = "loaded"
    private val engine = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/models/unload") { exchange ->
            unloaded += exchange.requestBody.readBytes().decodeToString()
            status = "unloaded"
            exchange.sendResponseHeaders(200, 2); exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        createContext("/models/load") { exchange ->
            loaded += exchange.requestBody.readBytes().decodeToString()
            status = "loaded"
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
    private val client = EngineClient("http://127.0.0.1:${engine.address.port}", clock = { now })

    @AfterTest fun stop() = engine.stop(0)

    @Test fun `an unused model stops after the idle time and frees its memory`() {
        now = 119_000
        assertEquals(emptyList(), client.unloadIdle(120))
        now = 120_000
        assertEquals(listOf("gemma"), client.unloadIdle(120))
        assertTrue(unloaded.single().contains("\"gemma\""))
        // Already stopped: nothing more to do.
        assertEquals(emptyList(), client.unloadIdle(120))
    }

    @Test fun `a model does not stop during an answer`() {
        val stream = client.open("{}")
        now = 600_000
        assertEquals(emptyList(), client.unloadIdle(120))
        stream.close()
        // The idle time counts from the end of the answer.
        now = 719_000
        assertEquals(emptyList(), client.unloadIdle(120))
        now = 720_000
        assertEquals(listOf("gemma"), client.unloadIdle(120))
    }

    @Test fun `zero keeps the model loaded`() {
        now = 10_000_000
        assertEquals(emptyList(), client.unloadIdle(0))
        assertTrue(unloaded.isEmpty())
    }

    @Test fun `a model is ready when it is loaded, and a stopped one is loaded once`() {
        assertTrue(client.modelReady("gemma")); assertFalse(client.modelReady("other"))
        client.loadIfNeeded("gemma")
        assertTrue(loaded.isEmpty())
        client.unloadModel("gemma"); client.loadIfNeeded("gemma")
        assertEquals(1, loaded.size)
        assertFailsWith<IllegalArgumentException> { client.loadIfNeeded("not-installed") }
    }
}
