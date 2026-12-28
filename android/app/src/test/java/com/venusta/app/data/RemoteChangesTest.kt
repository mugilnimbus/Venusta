package com.venusta.app.data

import com.venusta.app.integration.LedgerWithEverything
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteChangesTest {
    private fun change(type: String, id: String, payload: String? = null, action: String = "UPSERT", seq: Long = 1) =
        SyncChange(serverSeq = seq, scopeType = "GROUP", scopeId = "g", entityType = type, entityId = id, action = action, serverVersion = 1, payload = payload?.let(Json::parseToJsonElement))

    @Test fun `a group that changed last still comes before its expenses`() {
        val sent = listOf(change("GROUP", "g", seq = 4), change("GROUP_MEMBER", "m", seq = 2), change("GROUP_EXPENSE", "hotel", seq = 1), change("SETTLEMENT", "s", seq = 3))
        assertEquals(listOf("g", "hotel", "m", "s"), snapshotOrder(sent).map { it.entityId })
    }

    @Test fun `a deleted group keeps its place so the deletion wins`() {
        val sent = listOf(change("GROUP", "g", action = "DELETE", seq = 3), change("GROUP", "g", seq = 1), change("GROUP_EXPENSE", "hotel", seq = 2))
        assertEquals(listOf("UPSERT", "UPSERT", "DELETE"), snapshotOrder(sent).map { it.action })
    }

    @Test fun `every kind of record can be deleted by the server`() {
        val full = LedgerWithEverything.ledger
        FinanceRepository.allEntityOperations(full).filter { it.entityType !in setOf("PROFILE", "FINANCIAL_ACCOUNT") }.forEach { sent ->
            val delete = SyncChange(1, scopeType = sent.scopeType, scopeId = sent.scopeId, entityType = sent.entityType, entityId = sent.entityId, action = "DELETE", serverVersion = 2)
            val left = FinanceRepository.allEntityOperations(mergeRemote(full, delete)).map { it.entityType to it.entityId }
            assertFalse("${sent.entityType} is still there", (sent.entityType to sent.entityId) in left)
        }
    }

    @Test fun `an account that was deleted elsewhere is archived, so its entries keep it`() {
        val after = mergeRemote(FinanceState(), change("FINANCIAL_ACCOUNT", DEFAULT_CASH_ACCOUNT_ID, action = "DELETE"))
        assertFalse(after.financialAccounts.first { it.id == DEFAULT_CASH_ACCOUNT_ID }.active)
    }

    @Test fun `a changed group keeps the entries that this phone has`() {
        val dinner = SharedExpense("e", "Dinner", 4_000, "You", listOf("You", "Asha"), 1)
        val paidBack = Settlement("s", "Asha", "You", 2_000, 2)
        val state = FinanceState(groups = listOf(FriendGroup("g", "Trip", listOf("You", "Asha"), expenses = listOf(dinner), settlements = listOf(paidBack))))
        val after = mergeRemote(state, change("GROUP", "g", """{"id":"g","name":"Goa","members":["You","Ben"]}""")).groups.single()
        assertEquals("Goa" to listOf(dinner), after.name to after.expenses)
        assertEquals(listOf(paidBack), after.settlements)
        assertEquals(setOf("You", "Asha", "Ben"), after.members.toSet())
    }

    @Test fun `an unknown kind of record stops the sync instead of being lost`() {
        assertThrows(IllegalStateException::class.java) { mergeRemote(FinanceState(), change("PET", "p", "{}")) }
    }
}
