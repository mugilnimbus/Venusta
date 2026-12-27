package com.venusta.app.integration

import androidx.room.Room
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceDatabase
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.JvmAesGcmCipher
import com.venusta.app.data.PendingOperation
import com.venusta.app.data.SyncChange
import com.venusta.app.data.SyncOperationResult
import com.venusta.app.data.TransactionType
import com.venusta.app.data.normalizeFinanceState
import com.venusta.app.edits.LedgerEdits
import com.venusta.app.edits.LedgerWriter
import com.venusta.app.ledger.LedgerRecords
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An edit on its whole way: the encrypted database, a restart of the app, the sync queue, and another phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerFlowTest {
    private val context = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<FinanceDatabase>()

    private fun newDatabase() = Room.inMemoryDatabaseBuilder(context, FinanceDatabase::class.java).allowMainThreadQueries().build().also { databases += it }
    /** Starts the app on [database]; the same database again is a restart. */
    private fun start(database: FinanceDatabase) = FinanceRepository(context, database, JvmAesGcmCipher())
    private fun edits(repository: FinanceRepository) = LedgerEdits(object : LedgerWriter {
        override val state get() = repository.state.value
        override fun update(operations: List<PendingOperation>, transform: (FinanceState) -> FinanceState) = repository.update(operations, transform)
    })
    private fun LedgerEdits.spend(id: String?, amount: Long, day: LocalDate) = entries.saveTransaction(id, amount, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, day, "Lunch")
    /** What the server sends to another phone after it accepted [operations]. */
    private fun sent(operations: List<PendingOperation>) = operations.mapIndexed { i, it ->
        SyncChange(i + 1L, it.operationId, it.scopeType, it.scopeId, it.entityType, it.entityId, it.action, 1, it.payloadJson?.let(Json::parseToJsonElement))
    }

    @After fun closeDatabases() = databases.forEach { it.close() }

    @Test fun `an edit is still there after a restart, and still waits for sync`() {
        val database = newDatabase()
        val first = start(database)
        edits(first).spend("t", 1_200, LocalDate.of(2026, 5, 1))
        val second = start(database)
        assertEquals(first.state.value, second.state.value)
        assertEquals(listOf("t"), second.syncState.value.pending.map { it.entityId })
    }

    @Test fun `an accepted change leaves the queue, and a later edit builds on its version`() {
        val phone = start(newDatabase())
        edits(phone).spend("t", 1_200, LocalDate.of(2026, 5, 1))
        phone.completePush(phone.syncState.value.pending.map { SyncOperationResult(it.operationId, "ACCEPTED", serverVersion = 7, serverSeq = 1) })
        assertTrue(phone.syncState.value.pending.isEmpty())
        edits(phone).spend("t", 900, LocalDate.of(2026, 5, 1))
        assertEquals(7L, phone.syncState.value.pending.single().baseVersion)
    }

    @Test fun `a locked month refuses the edit and queues nothing`() {
        val phone = start(newDatabase())
        edits(phone).accounts.lockMonth(YearMonth.of(2026, 5))
        val waiting = phone.syncState.value.pending
        edits(phone).spend(null, 1_200, LocalDate.of(2026, 5, 1))
        assertTrue(phone.state.value.transactions.isEmpty())
        assertEquals(waiting, phone.syncState.value.pending)
        assertNotNull(phone.refusedChange.value)
    }

    @Test fun `another phone receives every kind of record`() {
        val other = start(newDatabase())
        other.applySnapshot(sent(FinanceRepository.allEntityOperations(LedgerWithEverything.ledger)), cursor = 99)
        // Only the starter budgets of a new phone come on top.
        assertEquals(setOf("BUDGET"), LedgerRecords.diff(normalizeFinanceState(LedgerWithEverything.ledger), other.state.value).onEach { assertNull(it.before) }.map { it.type }.toSet())
        assertEquals(LedgerWithEverything.ledger.ownerName, other.state.value.ownerName)
        assertEquals(99L, other.syncState.value.cursor)
        assertTrue("a received change is not sent back", other.syncState.value.pending.isEmpty())
    }

    @Test fun `an edit that waits for sync is not overwritten by the server`() {
        val phone = start(newDatabase())
        edits(phone).spend("t", 1_200, LocalDate.of(2026, 5, 1))
        val fromServer = sent(phone.syncState.value.pending).map { it.copy(payload = Json.parseToJsonElement(it.payload.toString().replace("1200", "5555"))) }
        phone.applyRemote(fromServer, cursor = 1)
        assertEquals(1_200L, phone.state.value.transactions.single().amountMinor)
    }

    @Test fun `a backup restores the ledger on a new phone`() {
        val phone = start(newDatabase())
        edits(phone).spend("t", 1_200, LocalDate.of(2026, 5, 1))
        val other = start(newDatabase())
        assertTrue(other.replaceFromJson(phone.exportJson()).isSuccess)
        assertEquals(phone.state.value, other.state.value)
    }
}
