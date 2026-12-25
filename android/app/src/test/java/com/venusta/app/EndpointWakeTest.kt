package com.venusta.app

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket

/** After Nimbus AI restarts, the next message starts its endpoint and goes through, instead of failing. */
class EndpointWakeTest {
    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun startServer(port: Int, bodies: MutableList<String>): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
            createContext("/v1/responses") { exchange ->
                bodies += exchange.requestBody.readBytes().decodeToString()
                val completed = """{"type":"response.completed","response":{"id":"r2","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Hello"}]}]}}"""
                val stream = "data: $completed\n\n".encodeToByteArray()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }

    @Test
    fun aRefusedConnectionWakesTheEndpointAndOpensTheChatAgain() = runBlocking {
        val port = freePort()
        val bodies = mutableListOf<String>()
        var server: HttpServer? = null
        var wakes = 0
        val endpoint = ResponsesEndpoint(
            RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
            wake = { wakes++; server = startServer(port, bodies) }
        )
        val transcript = ChatTranscript().apply {
            record(org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("content", "Spent 18 on lunch")), null, "Card ready")
        }
        val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief", transcript = transcript))
        try {
            val reply = session.sendUserMessageDetailed("What did I spend on lunch?")
            assertEquals("Hello", reply.text)
            assertEquals(1, wakes)
            // The reopened chat carries the earlier conversation.
            assertTrue(bodies.single(), bodies.single().contains("Spent 18 on lunch"))
        } finally {
            server?.stop(0)
        }
    }

    /** A frozen app's port accepts the connection and never answers. */
    @Test
    fun aFrozenEndpointIsWokenAndTheSameChatContinues() = runBlocking {
        val port = freePort()
        val bodies = mutableListOf<String>()
        val server = startServer(port, bodies)
        var frozen = false
        var wakes = 0
        val endpoint = ResponsesEndpoint(
            RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
            wake = { wakes++; frozen = false },
            probe = { if (frozen) silentPort { remoteJsonRequest("GET", "/v1/nimbus/status", it, "token", null, 500, 200) } }
        )
        val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief"))
        try {
            session.sendUserMessageDetailed("Hello")
            assertEquals("An awake endpoint is left alone", 0, wakes)
            frozen = true
            assertEquals("Hello", session.sendUserMessageDetailed("What is my balance now").text)
            assertEquals(1, wakes)
            assertEquals(2, bodies.size)
            assertTrue(bodies.last(), bodies.last().contains("previous_response_id"))
        } finally {
            server.stop(0)
        }
    }

    /** Returning to Venusta can freeze Nimbus AI again a moment after the wake, when the request is already sent. */
    @Test
    fun anEndpointFrozenDuringARequestIsWokenAndTheRequestCompletes() = runBlocking {
        val port = freePort()
        val thawed = java.util.concurrent.CountDownLatch(2)
        val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
            createContext("/v1/responses") { exchange ->
                bodies += exchange.requestBody.readBytes().decodeToString()
                thawed.await(10, java.util.concurrent.TimeUnit.SECONDS)
                val stream = "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r1\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Hello\"}]}]}}\n\n".encodeToByteArray()
                exchange.sendResponseHeaders(200, stream.size.toLong())
                exchange.responseBody.use { it.write(stream) }
            }
            start()
        }
        var probes = 0
        val endpoint = ResponsesEndpoint(
            RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
            // The first wake is undone by another freeze, so a second one is needed.
            wake = { thawed.countDown(); if (thawed.count == 1L) error("The screen did not open") },
            probe = { if (++probes > 1) silentPort { remoteJsonRequest("GET", "/v1/nimbus/status", it, "token", null, 500, 100) } },
            quietMillis = 150
        )
        val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief"))
        val startedAt = System.nanoTime()
        try {
            assertEquals("Hello", session.sendUserMessageDetailed("Hello").text)
            assertEquals("The request is sent once", 1, bodies.size)
            assertTrue("Woken, not waited out", System.nanoTime() - startedAt < 5_000_000_000L)
        } finally {
            server.stop(0)
        }
    }

    /** The phone closes Nimbus AI when memory runs short: its stream ends and nothing listens any more. */
    @Test
    fun anEndpointClosedDuringARequestIsStartedAndAskedAgainOnce() = runBlocking {
        for (textShown in listOf(false, true)) {
            val port = freePort()
            val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
            var restarted: HttpServer? = null
            var wakes = 0
            val dying = ServerSocket(port)
            val death = Thread {
                val socket = dying.accept()
                socket.getInputStream().read()
                val text = if (textShown) "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Hel\"}\n\n" else ""
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n$text".encodeToByteArray())
                socket.getOutputStream().flush()
                Thread.sleep(200)
                dying.close()
                socket.close()
            }.apply { start() }
            val endpoint = ResponsesEndpoint(
                RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
                wake = { wakes++; restarted = startServer(port, bodies) }, probe = {}
            )
            val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief"))
            try {
                val reply = runCatching { session.sendUserMessageDetailed("Spent 5 on tea").text }
                assertEquals("Text on the screen is not shown twice", !textShown, reply.getOrNull() == "Hello")
                assertEquals(if (textShown) 0 else 1, wakes)
                if (!textShown) assertTrue(bodies.single(), bodies.single().contains("Spent 5 on tea"))
            } finally {
                restarted?.stop(0)
                death.join(2_000)
            }
        }
    }

    /** Some phones close Nimbus AI without ending its connections, so the request would wait for minutes. */
    @Test
    fun anEndpointClosedWithoutEndingTheConnectionIsNotWaitedFor() = runBlocking {
        val port = freePort()
        val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        var restarted: HttpServer? = null
        val dying = ServerSocket(port)
        var open: java.net.Socket? = null
        val death = Thread { open = dying.accept(); dying.close() }.apply { start() }
        var probes = 0
        val endpoint = ResponsesEndpoint(
            RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
            wake = { restarted = startServer(port, bodies) },
            probe = { if (++probes == 2) throw java.net.ConnectException("refused") },
            quietMillis = 150
        )
        val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief"))
        val startedAt = System.nanoTime()
        try {
            assertEquals("Hello", session.sendUserMessageDetailed("Spent 5 on tea").text)
            assertTrue(bodies.single(), bodies.single().contains("Spent 5 on tea"))
            assertTrue("Not waited out", System.nanoTime() - startedAt < 5_000_000_000L)
        } finally {
            restarted?.stop(0); open?.close(); death.join(2_000)
        }
    }

    /** Locking the phone stops both apps; the request then runs out of time without an answer. */
    @Test
    fun aRequestLostWhileThePhoneWasLockedIsSentAgain() = runBlocking {
        for (locked in listOf(true, false)) {
            val port = freePort()
            val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
            var elapsed = 0L
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
                createContext("/v1/responses") { exchange ->
                    bodies += exchange.requestBody.readBytes().decodeToString()
                    if (bodies.size == 1) {
                        if (locked) elapsed += 600_000_000_000L
                        Thread.sleep(400)
                        exchange.close()
                    } else {
                        val stream = "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r1\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Hello\"}]}]}}\n\n".encodeToByteArray()
                        exchange.sendResponseHeaders(200, stream.size.toLong())
                        exchange.responseBody.use { it.write(stream) }
                    }
                }
                start()
            }
            val endpoint = ResponsesEndpoint(
                RemoteCredentials("http://127.0.0.1:$port", "token") { it }, label = "Nimbus AI", modelName = null,
                wake = {}, probe = {}, quietMillis = 100, clock = { System.nanoTime() + elapsed }
            )
            val session = ResponsesSession(endpoint, AiRuntimeSessionConfig(clientName = "test", systemPrompt = "Be brief"))
            try {
                val reply = runCatching { session.sendUserMessageDetailed("Hello").text }
                assertEquals("Only a pause explains the loss", locked, reply.getOrNull() == "Hello")
                if (locked) assertEquals(2, bodies.size)
            } finally {
                server.stop(0)
            }
        }
    }

    private suspend fun silentPort(block: suspend (String) -> Unit) {
        ServerSocket(0).use { block("http://127.0.0.1:${it.localPort}") }
    }
}
