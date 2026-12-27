package com.venusta.server.inference

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class InferenceSessionRegistryTest {
    private var now = 1_000L
    private val chats = InferenceSessionRegistry(idleTtlMillis = 60_000, maxSessionsPerUser = 2) { now }
    private val asha = UUID.randomUUID()
    private val ben = UUID.randomUUID()
    private val hello = listOf(userInputItem("hello"))

    private fun open(owner: UUID = asha, id: String = UUID.randomUUID().toString()): InferenceSession {
        now += 10
        return chats.open(owner, InferenceSessionOpenRequest(id, "Rules"), EngineSettings()).also { chats.rememberResponse(it, "resp_$id") }
    }
    private fun isOpen(session: InferenceSession) = chats.sessionForResponse(session.ownerUserId, session.latestResponseId!!) != null

    @Test fun `only the newest response of the own chat continues it`() {
        val chat = open()
        val first = chat.latestResponseId!!
        assertNull(chats.sessionForResponse(ben, first))
        chats.rememberResponse(chat, "resp_next")
        assertNull(chats.sessionForResponse(asha, first))
        assertEquals(chat.id, chats.sessionForResponse(asha, "resp_next"))
        chats.close(asha, chat.id)
        assertNull(chats.sessionForResponse(asha, "resp_next"))
    }

    @Test fun `another user cannot use, stop or close a chat`() {
        val chat = open()
        assertFailsWith<IllegalArgumentException> { chats.begin(ben, chat.id, hello) }
        assertFailsWith<IllegalArgumentException> { chats.cancel(ben, chat.id) }
        assertFailsWith<IllegalArgumentException> { chats.close(ben, chat.id) }
    }

    @Test fun `a chat answers one question at a time and remembers the answer`() {
        val chat = open()
        chats.begin(asha, chat.id, hello)
        assertFailsWith<IllegalArgumentException> { chats.begin(asha, chat.id, hello) }
        chats.complete(chat, hello, listOf(JsonPrimitive("answer")), InferenceUsage(8, 4, 3))
        assertEquals(hello + JsonPrimitive("answer") + userInputItem("next"), chats.begin(asha, chat.id, listOf(userInputItem("next"))).second)
    }

    @Test fun `an answer that failed leaves the chat as it was`() {
        val chat = open()
        chats.begin(asha, chat.id, hello)
        chats.finish(chat)
        assertEquals(hello, chats.begin(asha, chat.id, hello).second)
    }

    @Test fun `one more chat closes the longest unused one of the same user`() {
        val old = open(); val newer = open(); val other = open(ben)
        open()
        assertFalse(isOpen(old)); assertTrue(isOpen(newer)); assertTrue(isOpen(other))
    }

    @Test fun `a chat that is answering is never closed for a new one`() {
        val busy = open(); open()
        chats.begin(asha, busy.id, hello)
        val third = open()
        chats.begin(asha, third.id, hello)
        assertTrue(isOpen(busy))
        assertFailsWith<IllegalArgumentException> { open() }
    }

    @Test fun `an unused chat closes after the idle time`() {
        val chat = open()
        now += 60_001
        assertFailsWith<IllegalArgumentException> { chats.begin(asha, chat.id, hello) }
    }

    @Test fun `a tool result is taken only in a chat with tools`() {
        val chat = open()
        val result = buildJsonObject { put("type", "function_call_output"); put("call_id", "c1"); put("output", "{}") }
        assertFailsWith<IllegalArgumentException> { chats.begin(asha, chat.id, listOf(result)) }
    }

    @Test fun `a prompt that leaves no room for a chat is refused`() {
        val settings = EngineSettings(contextTokens = 1_024, maxOutputTokens = 64, reasoningEffort = "none")
        assertFailsWith<IllegalArgumentException> { chats.open(asha, InferenceSessionOpenRequest(UUID.randomUUID().toString(), "x".repeat(20_000)), settings) }
    }

    @Test fun `the status counts the tokens of one user`() {
        val chat = open()
        chats.begin(asha, chat.id, hello)
        chats.complete(chat, hello, emptyList(), InferenceUsage(80, 40, 30))
        assertEquals(110, chats.status(asha, ready = true, contextLimit = 16_384).totalTokens)
        assertEquals(0, chats.status(ben, ready = true, contextLimit = 16_384).totalTokens)
    }
}
