package com.venusta.app.sync

import com.venusta.app.data.SyncChange
import com.venusta.app.data.snapshotOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotOrderTest {
    private fun record(seq: Long, type: String, id: String, action: String = "UPSERT") =
        SyncChange(serverSeq = seq, scopeType = "GROUP", scopeId = "g", entityType = type, entityId = id, action = action, serverVersion = 1)

    @Test fun aGroupThatChangedLastStillComesBeforeItsExpenses() {
        val sent = listOf(record(4, "GROUP", "g"), record(2, "GROUP_MEMBER", "m"), record(1, "GROUP_EXPENSE", "hotel"), record(3, "SETTLEMENT", "s"))
        assertEquals(listOf("g", "hotel", "m", "s"), snapshotOrder(sent).map { it.entityId })
    }

    @Test fun aDeletedGroupKeepsItsPlaceSoTheDeletionWins() {
        val sent = listOf(record(3, "GROUP", "g", "DELETE"), record(1, "GROUP", "g"), record(2, "GROUP_EXPENSE", "hotel"))
        assertEquals(listOf("UPSERT", "UPSERT", "DELETE"), snapshotOrder(sent).map { it.action })
    }
}
