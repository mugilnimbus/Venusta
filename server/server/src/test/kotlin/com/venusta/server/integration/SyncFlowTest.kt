package com.venusta.server.integration

import com.venusta.server.database.first
import com.venusta.server.sync.SyncPushRequest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Phones and the server exchange records. */
internal class SyncFlowTest : RealServer() {
    @Test fun `the server accepts every kind of record that the phone uploads and returns it unchanged`() = server { client ->
        val phone = client.register("asha")
        val upload = json.decodeFromString<SyncPushRequest>(File(protocol, "ledger_upload.json").readText()).operations
        val results = client.push(phone, *upload.toTypedArray())
        results.zip(upload).forEach { (result, sent) -> assertEquals("ACCEPTED", result.status, "${sent.entityType}: ${result.errorCode}") }

        val restored = client.bootstrapAll(client.login("asha"), limit = 5)
        assertEquals(restored.size, restored.distinctBy { it.entityType + it.entityId }.size, "a page repeated a record")
        val byKey = restored.associateBy { it.entityType to it.entityId }
        upload.forEach { sent -> assertEquals(sent.payload, byKey[sent.entityType to sent.entityId]?.payload, "${sent.entityType} came back changed") }
    }

    @Test fun `a second phone gets edits and deletes`() = server { client ->
        val first = client.register("asha"); val second = client.login("asha")
        val account = account("Bank"); val lunch = expense(account, 1_200)
        client.push(first, account, lunch).forEach { assertEquals("ACCEPTED", it.status) }
        val start = client.pull(second, 0)
        assertEquals(setOf(account.entityId, lunch.entityId), start.changes.map { it.entityId }.toSet())

        val edited = lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 1_500))
        assertEquals("ACCEPTED", client.push(first, edited).single().status)
        val afterEdit = client.pull(second, start.nextCursor)
        assertEquals(JsonPrimitive(1_500), (afterEdit.changes.single().payload as JsonObject)["amountMinor"])

        val delete = edited.copy(operationId = newId(), action = "DELETE", baseVersion = 2, payload = null)
        assertEquals("ACCEPTED", client.push(first, delete).single().status)
        assertEquals("DELETE", client.pull(second, afterEdit.nextCursor).changes.single().action)
    }

    @Test fun `a change sent twice counts once and an old version is a conflict`() = server { client ->
        val token = client.register("asha")
        val account = account("Bank"); val lunch = expense(account, 1_200)
        client.push(token, account, lunch)
        // The answer was lost, so the phone sends the same change again.
        assertEquals("DUPLICATE", client.push(token, lunch).single().status)
        assertEquals(2, client.pull(token, 0).changes.size)

        client.push(token, lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 1_500)))
        val stale = client.push(token, lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 9_900))).single()
        assertEquals("CONFLICT", stale.status)
        assertEquals(JsonPrimitive(1_500), (stale.authoritativePayload as JsonObject)["amountMinor"])
    }

    @Test fun `one bad change saves nothing of its batch`() = server { client ->
        val token = client.register("asha")
        val account = account("Bank")
        val results = client.push(token, account, expense(account, 1_200), expense(account, -5))
        assertEquals(listOf("BATCH_ROLLED_BACK", "BATCH_ROLLED_BACK", "INVALID_CHANGE"), results.map { it.errorCode })
        assertTrue(client.pull(token, 0).changes.isEmpty())
    }

    @Test fun `another user never sees or changes personal records`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben")
        val account = account("Bank")
        client.push(asha, account)
        assertTrue(client.pull(ben, 0).changes.isEmpty())
        assertTrue(client.bootstrapAll(ben).isEmpty())
        val foreign = account.copy(operationId = newId(), scopeId = asha.user.id)
        assertEquals("REJECTED", client.push(ben, foreign).single().status)
    }

    @Test fun `a record that names a missing account is refused`() = server { client ->
        val token = client.register("asha")
        assertEquals("INVALID_CHANGE", client.push(token, expense(account("Never sent"), 1_200)).single().errorCode)
    }

    private fun JsonElement?.with(field: String, value: Long) = JsonObject((this as JsonObject) + (field to JsonPrimitive(value)))
    private val protocol = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/protocol") }.first { it.isDirectory }
}
