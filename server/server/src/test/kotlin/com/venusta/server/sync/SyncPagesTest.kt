package com.venusta.server.sync

import com.venusta.server.changes.SyncChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SyncPagesTest {
    private fun change(seq: Long, size: Int = 1) = SyncChange(
        serverSeq = seq, scopeType = "PERSONAL", scopeId = "u", entityType = "TRANSACTION", entityId = "e$seq", action = "UPSERT", serverVersion = 1,
        payload = buildJsonObject { put("note", "x".repeat(size)) }
    )

    @Test fun `a page says whether more records wait`() {
        val records = (1L..4L).map(::change)
        assertEquals(listOf(1L, 2L, 3L) to true, pageOf(records, 3).let { (page, more) -> page.map { it.serverSeq } to more })
        assertFalse(pageOf(records, 4).second)
    }

    @Test fun `a page stops before the size limit`() {
        assertEquals(listOf(1L, 2L), withinPageBytes(listOf(change(1, 40), change(2, 40), change(3, 40)), maxChars = 120).map { it.serverSeq })
    }

    @Test fun `one record over the limit still goes out, so the phone can move on`() {
        assertEquals(listOf(1L), withinPageBytes(listOf(change(1, 500), change(2, 10)), maxChars = 100).map { it.serverSeq })
    }
}
