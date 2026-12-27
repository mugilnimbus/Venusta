package com.venusta.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncResolutionTest {
    private fun op(id: String, entity: String = "e$id", action: String = "UPSERT", base: Long? = 1) =
        PendingOperation(id, "TRANSACTION", entity, action, "PERSONAL", "SELF", "{}", base)

    private fun result(id: String, status: String, version: Long? = null, code: String? = null) =
        SyncOperationResult(id, status, serverVersion = version, errorCode = code)

    @Test fun `accepted changes leave the queue`() {
        val outcome = resolvePush(LocalSyncState(pending = listOf(op("1"))), listOf(result("1", "ACCEPTED", 2)))
        assertTrue(outcome.sync.pending.isEmpty())
        assertEquals(2L, outcome.sync.entityVersions["PERSONAL:SELF:TRANSACTION:e1"])
    }

    @Test fun `stale version is rebased and sent again`() {
        val outcome = resolvePush(LocalSyncState(pending = listOf(op("1"))), listOf(result("1", "CONFLICT", 5, "STALE_VERSION")))
        assertEquals(5L, outcome.sync.pending.single().baseVersion)
        assertTrue(outcome.progressed)
    }

    @Test fun `missing entity becomes a create and a delete is dropped`() {
        val outcome = resolvePush(
            LocalSyncState(pending = listOf(op("1"), op("2", action = "DELETE"))),
            listOf(result("1", "CONFLICT", code = "ENTITY_MISSING"), result("2", "CONFLICT", code = "ENTITY_MISSING"))
        )
        assertEquals(listOf("1"), outcome.sync.pending.map { it.operationId })
        assertEquals(null, outcome.sync.pending.single().baseVersion)
    }

    @Test fun `a refused change is held and innocent changes stay queued`() {
        val outcome = resolvePush(
            LocalSyncState(pending = listOf(op("bad"), op("ok"))),
            listOf(result("bad", "REJECTED", code = "NOT_GROUP_ADMIN"), result("ok", "REJECTED", code = "BATCH_ROLLED_BACK"))
        )
        assertEquals(listOf("ok"), outcome.sync.pending.map { it.operationId })
        assertEquals("NOT_GROUP_ADMIN", outcome.sync.held.single().errorCode)
        assertFalse(outcome.progressed)
        assertEquals(1, outcome.newlyHeld.size)
    }

    @Test fun `a group delete by a member who is not admin is dropped and the next pull starts over`() {
        val delete = PendingOperation("del", "GROUP", "g1", "DELETE", "GROUP", "g1", null, 3)
        val outcome = resolvePush(
            LocalSyncState(cursor = 900, pending = listOf(delete), entityVersions = mapOf(delete.entityKey() to 3L)),
            listOf(result("del", "REJECTED", code = "NOT_GROUP_ADMIN"))
        )
        assertTrue(outcome.sync.pending.isEmpty())
        assertTrue(outcome.sync.held.isEmpty())
        assertEquals(0L, outcome.sync.cursor)
        assertTrue(outcome.progressed)
    }

    /** A group made and deleted before its first sync: the server refuses everything, and there is nothing to report. */
    @Test fun `a deleted group takes its refused changes with it`() {
        fun change(id: String, type: String, action: String, group: String) = PendingOperation(id, type, if (type == "GROUP") group else id, action, "GROUP", group, null, null)
        val gone = listOf(change("expense", "GROUP_EXPENSE", "UPSERT", "g1"), change("paid", "SETTLEMENT", "UPSERT", "g1"), change("del", "GROUP", "DELETE", "g1"))
        val kept = change("other", "GROUP_EXPENSE", "UPSERT", "g2")
        val refused = resolvePush(LocalSyncState(pending = gone + kept + op("mine")), (gone + kept).map { result(it.operationId, "REJECTED", code = "NOT_GROUP_MEMBER") }).sync
        val after = withoutDeletedGroups(refused)
        assertEquals("a group that is still on the phone keeps its warning", listOf("other"), after.held.map { it.operation.operationId })
        assertEquals(listOf("mine"), after.pending.map { it.operationId })
    }
}
