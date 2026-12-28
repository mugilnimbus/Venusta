package com.venusta.app.data

import androidx.room.Room
import com.venusta.app.integration.LedgerWithEverything
import com.venusta.app.ledger.RecordChange
import java.util.Base64
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The encrypted ledger storage, one row per record: real Room in memory, a real AES-GCM cipher, and attachments in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerStoreTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), FinanceDatabase::class.java).allowMainThreadQueries().build()
    private val cipher = JvmAesGcmCipher()
    private val files = MemoryAttachmentFiles()
    private val store = LedgerStore(database, cipher, files)
    /** Reads with a new store, as the app does after a restart. */
    private fun reopened() = LedgerStore(database, cipher, files).load()

    private val everything = StoredLedger(
        LedgerWithEverything.ledger,
        LocalSyncState(cursor = 4_821, pending = listOf(operation(5), operation(2)), initialUploadQueued = true,
            entityVersions = mapOf("user/u-1/transaction/tx-a" to 3L), held = listOf(HeldOperation(operation(4), "forbidden")))
    )

    @After fun closeDatabase() = database.close()

    @Test fun `a ledger with every kind of record comes back exactly`() {
        store.save(null, everything)
        assertEquals(everything, reopened())
    }

    @Test fun `deleting everything leaves no rows and no files`() {
        store.save(null, everything)
        val empty = StoredLedger(
            FinanceState(financialAccounts = emptyList(), categories = emptyList(), budgets = emptyList()),
            LocalSyncState()
        )
        store.save(everything, empty)
        assertEquals("the default accounts do not come back", empty, reopened())
        assertEquals(0, count("ledger_records") + count("sync_records") + files.list().size)
    }

    @Test fun `records of different kinds with the same id do not overwrite each other`() {
        val id = "same"
        val saved = StoredLedger(FinanceState(
            transactions = listOf(transaction(id, attachments = listOf(attachment(id, 3_000)))),
            transfers = listOf(AccountTransfer(id, 2_500, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_SAVINGS_ACCOUNT_ID, DAY)),
            expenseSets = listOf(ExpenseSet(id, "Set")),
            investmentEntries = listOf(InvestmentEntry(id, id, InvestmentEntryType.CONTRIBUTION, 10_000, "Capital", epochDay = DAY, attachments = listOf(attachment(id, 4_000))))
        ), LocalSyncState())
        store.save(null, saved)
        assertEquals(saved, reopened())
    }

    @Test fun `one new entry among 10000 writes one row`() {
        val before = StoredLedger(FinanceState(transactions = List(10_000) { transaction("tx-$it") }), LocalSyncState())
        store.save(null, before)
        val after = before.copy(finance = before.finance.copy(transactions = listOf(transaction("new")) + before.finance.transactions))
        assertEquals(SaveReport(rowsWritten = 1, rowsDeleted = 0, filesWritten = 0), store.save(before, after))
        assertEquals(after, reopened())
    }

    /** Entries are added at the front, edited, moved to the front and deleted, in one long run of saves. */
    @Test fun `the order of the entries survives many mixed changes`() {
        val random = Random(20261206)
        var current = StoredLedger(FinanceState(transactions = List(20) { transaction("tx-$it") }), LocalSyncState())
        store.save(null, current)
        repeat(60) { step ->
            val entries = current.finance.transactions
            val picked = entries[random.nextInt(entries.size)]
            val others = entries - picked
            val next = current.copy(finance = current.finance.copy(transactions = when (step % 4) {
                0 -> listOf(transaction("new-$step")) + entries
                1 -> listOf(picked.copy(note = "edit $step")) + others
                2 -> entries.map { if (it == picked) it.copy(amountMinor = 1L + step) else it }
                else -> others
            }))
            store.save(current, next)
            assertEquals("after step $step", next, reopened())
            current = next
        }
    }

    /** Android cannot read a database row over about 2 MB, so attachments live in files. */
    @Test fun `a five megabyte attachment stays out of the database rows`() {
        val saved = StoredLedger(FinanceState(transactions = listOf(transaction("big", attachments = listOf(attachment("photo", 5 * 1024 * 1024))))), LocalSyncState())
        store.save(null, saved)
        val largest = query("SELECT MAX(LENGTH(ciphertext)) FROM ledger_records") { it.getLong(0) }.single()
        assertTrue("largest row: $largest", largest < 512 * 1024)
        assertEquals(saved, reopened())
    }

    @Test fun `a damaged record stops the load and nothing is overwritten`() {
        store.save(null, everything)
        val (key, sealed) = query("SELECT recordKey, ciphertext FROM ledger_records LIMIT 1") { it.getString(0) to it.getString(1) }.single()
        val damaged = sealed.replaceRange(20, 21, if (sealed[20] == 'A') "B" else "A")
        database.openHelper.writableDatabase.execSQL("UPDATE ledger_records SET ciphertext = ? WHERE recordKey = ?", arrayOf<Any?>(damaged, key))
        val rows = allRows()
        assertThrows(LedgerStoreException::class.java) { reopened() }
        assertEquals(rows, allRows())
    }

    @Test fun `a failure before the end of the transaction undoes the whole save`() {
        store.save(null, everything)
        val after = everything.copy(finance = everything.finance.copy(transactions = listOf(transaction("new")), budgets = emptyList()))
        assertThrows(IllegalStateException::class.java) {
            store.inTransaction { store.save(everything, after); error("failed after the save") }
        }
        assertEquals(everything, reopened())
    }

    @Test fun `history keeps earlier versions newest first and encrypted`() {
        val first = RecordChange("TRANSACTION", "SELF", "tx-1", "{\"amountMinor\":1}", "{\"amountMinor\":2}")
        val second = first.copy(before = first.after, after = null)
        store.saveHistory(listOf(first), 1_000)
        store.saveHistory(listOf(second, first.copy(id = "created", before = null)), 2_000)
        assertEquals(listOf(2_000L to second, 1_000L to first), store.history("TRANSACTION", "SELF", "tx-1"))
        assertTrue("a created record has no earlier version", store.history("TRANSACTION", "SELF", "created").isEmpty())
        assertTrue(query("SELECT ciphertext FROM record_history") { it.getString(0) }.none { "amountMinor" in it })
        store.clearHistory()
        assertTrue(store.history("TRANSACTION", "SELF", "tx-1").isEmpty())
    }

    @Test fun `nothing readable reaches the database or the file names`() {
        val secret = "MARKERQX"
        store.save(null, StoredLedger(
            FinanceState(
                transactions = listOf(transaction("tx", attachments = listOf(attachment("a", 1_000).copy(fileName = "$secret.pdf"))).copy(amountMinor = 987_654_321, category = secret, note = secret)),
                budgets = listOf(Budget(secret, 987_654_321)),
                categories = listOf(LedgerCategory("c", secret, TransactionType.EXPENSE)),
                groups = listOf(FriendGroup("g", secret, listOf("You", secret), expenses = listOf(SharedExpense("e", secret, 6_000, secret, listOf("You", secret), DAY)))),
                loans = listOf(Loan("l", secret, LoanDirection.BORROWED, 500_000, DEFAULT_BANK_ACCOUNT_ID, DAY, note = secret))
            ),
            LocalSyncState(pending = listOf(operation(1).copy(payloadJson = "{\"note\":\"$secret\"}")))
        ))
        val visible = allRows() + files.contents.flatMap { listOf(it.key, it.value) }
        assertEquals(emptyList<String>(), visible.filter { secret in it || "987654321" in it })
    }

    private fun <T> query(sql: String, read: (android.database.Cursor) -> T): List<T> =
        database.openHelper.readableDatabase.query(sql).use { cursor -> buildList { while (cursor.moveToNext()) add(read(cursor)) } }
    private fun count(table: String) = query("SELECT COUNT(*) FROM $table") { it.getInt(0) }.single()
    private fun allRows() = listOf("ledger_records", "ledger_settings", "sync_records", "sync_settings").flatMap { table ->
        query("SELECT * FROM $table") { row -> (0 until row.columnCount).joinToString("|") { row.getString(it).orEmpty() } }
    }

    private class MemoryAttachmentFiles : AttachmentFiles {
        val contents = linkedMapOf<String, String>()
        override fun write(name: String, ciphertext: String) { contents[name] = ciphertext }
        override fun read(name: String): String? = contents[name]
        override fun delete(name: String) { contents.remove(name) }
        override fun list(): Set<String> = contents.keys.toSet()
    }

    private companion object {
        const val DAY = 20_800L
        fun transaction(id: String, attachments: List<EntryAttachment> = emptyList()) =
            Transaction(id, 1_250, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, DAY, attachments = attachments)
        fun attachment(id: String, size: Int) =
            EntryAttachment(id, "$id.jpg", "image/jpeg", size.toLong(), Base64.getEncoder().encodeToString(Random(size).nextBytes(size)))
        fun operation(n: Int) = PendingOperation("op-$n", "transaction", "tx-$n", "upsert", "user", "u-1", "{\"id\":\"tx-$n\"}", n.toLong(), 1_773_446_400_000L + n)
    }
}
