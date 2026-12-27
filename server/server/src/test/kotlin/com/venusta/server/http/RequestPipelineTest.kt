package com.venusta.server.http

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What every request passes before and after its route. */
class RequestPipelineTest {
    private fun app(test: suspend (HttpClient) -> Unit) = testApplication {
        application {
            install(ContentNegotiation) { json() }
            installRequestLog()
            onEveryAnswer { method, path, status, _ -> answers += "$method $path $status" }
            installErrorAnswers()
            installRequestChecks(largeBodies = mapOf("/large" to 200_000L))
            attributes.put(TrustedProxyKey, TrustedProxy("localhost", ""))
            routing {
                post("/small") { call.respondText("read ${call.receiveText().length}") }
                post("/large") { call.respondText("read ${call.receiveText().length}") }
                get("/refused") { throw IllegalArgumentException("Choose an account") }
                get("/broken") { error("connection string with a secret") }
            }
        }
        test(client)
    }
    private val answers = CopyOnWriteArrayList<String>()

    @Test fun `only the named paths take a body over 64 KB`() = app { client ->
        assertEquals("read 65536", client.post("/small") { setBody("x".repeat(65_536)) }.bodyAsText())
        assertEquals(413, client.post("/small?large=1") { setBody("x".repeat(65_537)) }.status.value)
        assertEquals("read 200000", client.post("/large?from=phone") { setBody("x".repeat(200_000)) }.bodyAsText())
        assertEquals(413, client.post("/large") { setBody("x".repeat(200_001)) }.status.value)
    }

    @Test fun `a refused request says why and a broken one says nothing about the inside`() = app { client ->
        val refused = client.get("/refused")
        assertEquals(400, refused.status.value)
        assertTrue("Choose an account" in refused.bodyAsText())
        val broken = client.get("/broken")
        assertEquals(500, broken.status.value)
        assertFalse("secret" in broken.bodyAsText())
    }

    @Test fun `the answer carries the request ID of the phone`() = app { client ->
        assertEquals("phone-1234abcd", client.get("/refused") { header(REQUEST_ID_HEADER, "phone-1234abcd") }.headers[REQUEST_ID_HEADER])
    }

    @Test fun `each answer is counted once, failures too`() = app { client ->
        client.post("/small?x=1") { setBody("x") }
        client.get("/broken")
        assertEquals(listOf("POST /small 200", "GET /broken 500"), answers.toList())
    }
}
