package com.venusta.app.sync

import com.venusta.app.data.PendingOperation
import org.junit.Test
import org.junit.Assert.assertEquals

/** ADR 0011: each change goes only to the server that hosts its records. */
class GroupServerRoutingTest {
    private fun op(scopeType: String, scopeId: String) = PendingOperation("op-$scopeType-$scopeId", "X", "e", "UPSERT", scopeType, scopeId)

    private val pending = listOf(op("PERSONAL", "me"), op("GROUP", "home-group"), op("GROUP", "friend-group"))

    @Test fun `the main server gets personal records and its own groups`() {
        assertEquals(listOf("me", "home-group"), pendingForMain(pending, setOf("friend-group")).map { it.scopeId })
    }

    @Test fun `with no group servers the main server gets everything`() {
        assertEquals(pending, pendingForMain(pending, emptySet()))
    }

    @Test fun `a group server gets only the groups it hosts`() {
        assertEquals(listOf("friend-group"), pendingForServer(pending, setOf("friend-group")).map { it.scopeId })
    }

    @Test fun `a group server never gets personal records`() {
        assertEquals(emptyList<PendingOperation>(), pendingForServer(pending, setOf("me")))
    }

    @Test fun `server addresses compare without a trailing slash`() {
        assertEquals("https://friend.example.ts.net", normalizeServerUrl(" https://friend.example.ts.net/ "))
    }
}
