package com.venusta.app.data

import androidx.room.Room
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.SecureRandom
import java.time.LocalDate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Tests for the one-row-per-record ledger storage (slice 2 contract, acceptance items 1-8).
 * Real Room (in-memory, Robolectric), a real JVM AES-GCM cipher, and an in-memory attachment folder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerStoreTest {
    private lateinit var database: FinanceDatabase
    private lateinit var cipher: JvmAesGcmCipher
    private lateinit var files: MemoryAttachmentFiles
    private lateinit var store: LedgerStore

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), FinanceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        cipher = JvmAesGcmCipher()
        files = MemoryAttachmentFiles()
        store = LedgerStore(database, cipher, files)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    // ---------------------------------------------------------------- 1. Round trip

    @Test
    fun test_realistic_ledger_round_trips_exactly_with_list_order() {
        // Contract acceptance 1: every record kind, several groups, attachments, pending/held/entityVersions round-trip, order included.
        val saved = realisticLedger()

        store.save(null, saved)
        val loaded = LedgerStore(database, cipher, files).load()

        assertNotNull("expected a stored ledger after save, actual null", loaded)
        assertEquals("expected finance state to round-trip exactly (order included)", saved.finance, loaded!!.finance)
        assertEquals("expected pending order ${saved.sync.pending.map { it.operationId }}, actual ${loaded.sync.pending.map { it.operationId }}",
            saved.sync.pending, loaded.sync.pending)
        assertEquals("expected held operations to round-trip in order", saved.sync.held, loaded.sync.held)
        assertEquals("expected entityVersions to round-trip", saved.sync.entityVersions, loaded.sync.entityVersions)
        assertEquals("expected the whole StoredLedger to be equal", saved, loaded)
    }

    @Test
    fun test_emptied_lists_load_as_empty_not_as_defaults() {
        // Contract acceptance 1 + Rows: a list with no rows must load as empty (not the FinanceState defaults), and load() is not null.
        val before = realisticLedger()
        store.save(null, before)
        val emptied = StoredLedger(
            before.finance.copy(
                financialAccounts = emptyList(), transactions = emptyList(), categories = emptyList(), budgets = emptyList(),
                groups = emptyList(), expenseSets = emptyList(), transfers = emptyList(), loans = emptyList(),
                loanPayments = emptyList(), scheduledPayments = emptyList(), investments = emptyList(),
                investmentAccounts = emptyList(), investmentEntries = emptyList(), investmentValuations = emptyList(),
                exchangeRates = emptyList()
            ),
            before.sync.copy(pending = emptyList(), held = emptyList(), entityVersions = emptyMap())
        )

        store.save(before, emptied)
        val loaded = LedgerStore(database, cipher, files).load()

        assertNotNull("expected a ledger with only settings to load as non-null, actual null", loaded)
        assertEquals("expected every list empty after deleting all records", emptied, loaded)
        assertEquals("expected 0 ledger_records rows, actual ${count("ledger_records")}", 0, count("ledger_records"))
        assertEquals("expected 0 sync_records rows, actual ${count("sync_records")}", 0, count("sync_records"))
        assertTrue("expected no attachment files left, actual ${files.list()}", files.list().isEmpty())
    }

    @Test
    fun test_records_of_different_kinds_with_the_same_id_do_not_overwrite_each_other() {
        // Contract Rows: recordKey is unique across kinds (kind + ids); attachment file names hash (kind, record ID, attachment ID).
        val sharedId = "rec-0001"
        val bytesTx = Random(11).nextBytes(3_000)
        val bytesEntry = Random(12).nextBytes(4_000)
        val bytesTx2 = Random(13).nextBytes(5_000)
        val finance = FinanceState(
            transactions = listOf(
                transaction(sharedId, attachments = listOf(attachment("att-same", bytesTx))),
                transaction("rec-0002", attachments = listOf(attachment("att-same", bytesTx2)))
            ),
            transfers = listOf(AccountTransfer(sharedId, 2_500, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_SAVINGS_ACCOUNT_ID, DAY)),
            expenseSets = listOf(ExpenseSet(sharedId, "Set")),
            investmentEntries = listOf(
                InvestmentEntry(sharedId, "inv-1", InvestmentEntryType.CONTRIBUTION, 10_000, "Capital", epochDay = DAY,
                    attachments = listOf(attachment("att-same", bytesEntry)))
            ),
            investmentValuations = listOf(InvestmentValuation(sharedId, "inv-1", 12_000, DAY))
        )
        val saved = StoredLedger(finance, LocalSyncState(pending = listOf(op(1, "transaction", sharedId)),
            held = listOf(HeldOperation(op(1, "transaction", sharedId), "conflict"))))

        store.save(null, saved)
        val loaded = LedgerStore(database, cipher, files).load()

        assertEquals("expected every same-ID record of a different kind to survive", saved, loaded)
        assertEquals("expected 3 attachment files (one per record), actual ${files.list().size}", 3, files.list().size)
        val loadedEntry = loaded!!.finance.investmentEntries.single().attachments.single()
        assertArrayEquals("expected the investment entry to keep its own attachment bytes", bytesEntry, Base64.getDecoder().decode(loadedEntry.base64Data))
    }

    // ---------------------------------------------------------------- 2-3. Rows written

    @Test
    fun test_adding_one_transaction_to_10000_writes_exactly_one_row() {
        // Contract acceptance 2: adding one transaction to 10,000 writes 1 record row and no settings row (settings unchanged).
        val before = StoredLedger(FinanceState(transactions = manyTransactions(10_000)), LocalSyncState(cursor = 7))
        store.save(null, before)
        val rowsBefore = count("ledger_records")
        val added = transaction("tx-new-0001", amountMinor = 4_250, epochDay = DAY + 1)
        val after = before.copy(finance = before.finance.copy(transactions = listOf(added) + before.finance.transactions))

        val report = store.save(before, after)

        assertEquals("expected rowsWritten 1, actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected rowsDeleted 0, actual ${report.rowsDeleted}", 0, report.rowsDeleted)
        assertEquals("expected filesWritten 0, actual ${report.filesWritten}", 0, report.filesWritten)
        assertEquals("expected ledger_records ${rowsBefore + 1}, actual ${count("ledger_records")}", rowsBefore + 1, count("ledger_records"))
        assertEquals("expected the new transaction first and the rest in order", after, store.load())
    }

    @Test
    fun test_appending_at_the_end_of_a_list_writes_exactly_one_row() {
        // Contract acceptance 3: an append (loanPayments + planned) writes 1 row.
        val payments = List(50) { loanPayment(it) }
        val before = StoredLedger(FinanceState(loans = listOf(loan("loan-1")), loanPayments = payments), LocalSyncState())
        store.save(null, before)
        val after = before.copy(finance = before.finance.copy(loanPayments = payments + loanPayment(50)))

        val report = store.save(before, after)

        assertEquals("expected rowsWritten 1, actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected rowsDeleted 0, actual ${report.rowsDeleted}", 0, report.rowsDeleted)
        assertEquals("expected the appended payment last", after, store.load())
    }

    @Test
    fun test_editing_a_transaction_from_years_ago_writes_exactly_one_row() {
        // Contract acceptance 3: editing one old transaction (moved to the front) writes 1 row.
        val before = StoredLedger(FinanceState(transactions = manyTransactions(10_000)), LocalSyncState())
        store.save(null, before)
        val oldest = before.finance.transactions.last()
        val edited = oldest.copy(note = "Corrected receipt", amountMinor = oldest.amountMinor + 1)
        val after = before.copy(finance = before.finance.copy(
            transactions = listOf(edited) + before.finance.transactions.filterNot { it.id == oldest.id }))

        val report = store.save(before, after)

        assertEquals("expected rowsWritten 1, actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected rowsDeleted 0, actual ${report.rowsDeleted}", 0, report.rowsDeleted)
        assertEquals("expected the edited transaction first, the rest unchanged", after, store.load())
    }

    @Test
    fun test_deleting_one_transaction_deletes_exactly_one_row() {
        // Contract acceptance 3: deleting one record deletes 1 row and writes none.
        val before = StoredLedger(FinanceState(transactions = manyTransactions(10_000)), LocalSyncState())
        store.save(null, before)
        val removed = before.finance.transactions[4_321]
        val after = before.copy(finance = before.finance.copy(transactions = before.finance.transactions.filterNot { it.id == removed.id }))

        val report = store.save(before, after)

        assertEquals("expected rowsDeleted 1, actual ${report.rowsDeleted}", 1, report.rowsDeleted)
        assertEquals("expected rowsWritten 0, actual ${report.rowsWritten}", 0, report.rowsWritten)
        assertEquals("expected the list without the deleted record, order kept", after, store.load())
    }

    @Test
    fun test_settings_change_writes_only_the_settings_row() {
        // Contract Diff + acceptance 2: settings rows are written only when they change; a settings change writes exactly that row.
        val before = realisticLedger()
        store.save(null, before)
        val recordsBefore = dump("ledger_records")
        val settingsBefore = dump("ledger_settings")
        val syncBefore = dump("sync_records") to dump("sync_settings")
        val after = before.copy(finance = before.finance.copy(ownerName = "Asha R", colorTheme = AppColorTheme.SUNSET))

        val report = store.save(before, after)

        assertEquals("expected rowsWritten 1 (ledger_settings), actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected rowsDeleted 0, actual ${report.rowsDeleted}", 0, report.rowsDeleted)
        assertEquals("expected ledger_records untouched", recordsBefore, dump("ledger_records"))
        assertEquals("expected sync tables untouched", syncBefore, dump("sync_records") to dump("sync_settings"))
        assertNotEquals("expected the ledger_settings row rewritten", settingsBefore, dump("ledger_settings"))
        assertEquals("expected the new settings to load", after, store.load())
    }

    @Test
    fun test_sync_only_change_writes_exactly_one_sync_row() {
        // Contract acceptance 2 + Order: adding one pending operation (finance object unchanged) writes 1 sync row.
        val before = realisticLedger()
        store.save(null, before)
        val recordsBefore = dump("ledger_records")
        val syncRowsBefore = count("sync_records")
        val after = StoredLedger(before.finance, before.sync.copy(pending = before.sync.pending + op(90, "transaction", "tx-c")))

        val report = store.save(before, after)

        assertEquals("expected rowsWritten 1, actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected rowsDeleted 0, actual ${report.rowsDeleted}", 0, report.rowsDeleted)
        assertEquals("expected sync_records ${syncRowsBefore + 1}, actual ${count("sync_records")}", syncRowsBefore + 1, count("sync_records"))
        assertEquals("expected ledger_records untouched", recordsBefore, dump("ledger_records"))
        assertEquals("expected the new pending operation last in the outbox", after, store.load())
    }

    @Test
    fun test_saving_an_unchanged_ledger_writes_nothing() {
        // Contract Diff: compare plaintext JSON, never ciphertexts; an equal state writes 0 rows and 0 files.
        val before = realisticLedger()
        store.save(null, before)
        val allBefore = dumpAll()
        val equalCopy = realisticLedger()

        val report = store.save(before, equalCopy)

        assertEquals("expected SaveReport(0, 0, 0), actual $report", SaveReport(0, 0, 0), report)
        assertEquals("expected every row byte-identical", allBefore, dumpAll())
    }

    // ---------------------------------------------------------------- Order

    @Test
    fun test_order_survives_64_mixed_front_adds_appends_edits_and_deletes() {
        // Contract Order: load() rebuilds every list (records, group expenses, pending, held) exactly after each mixed change.
        var current = smallLedger()
        var writer = LedgerStore(database, cipher, files)
        writer.save(null, current)
        val rng = Random(20261206)
        var nextId = 1_000

        for (step in 0 until 64) {
            if (step % 10 == 9) writer = LedgerStore(database, cipher, files) // an app restart between saves
            val change = (step * 3) % 8
            val f = current.finance
            val s = current.sync
            val next = when (change) {
                0 -> current.copy(finance = f.copy(transactions = listOf(transaction(id("mx-tx", nextId++))) + f.transactions))
                1 -> current.copy(finance = f.copy(loanPayments = f.loanPayments + loanPayment(nextId++)))
                2 -> if (f.transactions.isEmpty()) current else {
                    val picked = f.transactions[rng.nextInt(f.transactions.size)]
                    val edited = picked.copy(note = "edit $step", amountMinor = picked.amountMinor + step)
                    current.copy(finance = f.copy(transactions = listOf(edited) + f.transactions.filterNot { it.id == picked.id }))
                }
                3 -> if (f.transactions.isEmpty()) current else {
                    val picked = f.transactions[rng.nextInt(f.transactions.size)]
                    current.copy(finance = f.copy(transactions = f.transactions.filterNot { it.id == picked.id }))
                }
                4 -> current.copy(sync = s.copy(pending = s.pending + op(nextId++, "transaction", "tx-$step")))
                5 -> if (s.pending.isEmpty()) current else current.copy(sync = s.copy(
                    pending = s.pending.drop(1),
                    held = s.held + HeldOperation(s.pending.first(), "rejected_$step")
                ))
                6 -> {
                    val group = f.groups[rng.nextInt(f.groups.size)]
                    val expense = sharedExpense(id("mx-exp", nextId++))
                    current.copy(finance = f.copy(groups = f.groups.map { if (it.id == group.id) it.copy(expenses = listOf(expense) + it.expenses) else it }))
                }
                else -> {
                    val group = f.groups[rng.nextInt(f.groups.size)]
                    val payments = if (f.loanPayments.size > 2) f.loanPayments.filterIndexed { i, _ -> i != f.loanPayments.size / 2 } else f.loanPayments
                    val groups = f.groups.map { g ->
                        if (g.id != group.id || g.expenses.isEmpty()) g else {
                            val moved = g.expenses.last().copy(note = "moved $step")
                            g.copy(expenses = listOf(moved) + g.expenses.dropLast(1), settlements = g.settlements.drop(1))
                        }
                    }
                    current.copy(finance = f.copy(loanPayments = payments, groups = groups))
                }
            }
            writer.save(current, next)
            val loaded = LedgerStore(database, cipher, files).load()
            assertEquals("step $step (change $change): expected load() to equal the in-memory state", next, loaded)
            current = next
        }
    }

    @Test
    fun test_order_survives_300_repeated_front_adds_and_end_appends() {
        // Contract Order: positions must not run out or collide after many adds at the same end (renumber if needed).
        var current = smallLedger()
        store.save(null, current)

        for (i in 0 until 300) {
            val f = current.finance
            val s = current.sync
            var next = if (i % 2 == 0) {
                current.copy(finance = f.copy(transactions = listOf(transaction(id("front", i))) + f.transactions))
            } else {
                current.copy(finance = f.copy(loanPayments = f.loanPayments + loanPayment(10_000 + i)))
            }
            if (i % 3 == 0) next = next.copy(sync = s.copy(pending = s.pending + op(20_000 + i, "transaction", "front-$i")))
            if (i % 7 == 0) next = next.copy(finance = next.finance.copy(groups = next.finance.groups.mapIndexed { index, g ->
                if (index == 0) g.copy(expenses = listOf(sharedExpense(id("front-exp", i))) + g.expenses) else g
            }))
            store.save(current, next)
            current = next
            if (i % 50 == 49) assertEquals("after $i adds: expected load() to equal the in-memory state", current, store.load())
        }
        assertEquals("after 300 adds: expected load() to equal the in-memory state", current, LedgerStore(database, cipher, files).load())
    }

    // ---------------------------------------------------------------- 4. Attachments

    @Test
    fun test_five_megabyte_attachment_round_trips_byte_for_byte() {
        // Contract acceptance 4: a 5 MB attachment round-trips byte for byte.
        val bytes = Random(5).nextBytes(5 * 1024 * 1024)
        val saved = StoredLedger(FinanceState(transactions = listOf(transaction("tx-big", attachments = listOf(attachment("att-big", bytes))))), LocalSyncState())

        store.save(null, saved)
        val loaded = LedgerStore(database, cipher, files).load()

        val loadedBytes = Base64.getDecoder().decode(loaded!!.finance.transactions.single().attachments.single().base64Data)
        assertEquals("expected ${bytes.size} bytes, actual ${loadedBytes.size}", bytes.size, loadedBytes.size)
        assertArrayEquals("expected identical attachment bytes", bytes, loadedBytes)
        assertEquals("expected the whole ledger equal", saved, loaded)
    }

    @Test
    fun test_no_row_is_larger_than_512_kb_with_a_five_megabyte_attachment() {
        // Contract acceptance 4: attachment bytes are never inside a row; no row is above 512 KB.
        val bytes = Random(6).nextBytes(5 * 1024 * 1024)
        val base = realisticLedger()
        val saved = base.copy(finance = base.finance.copy(transactions = listOf(transaction("tx-big", attachments = listOf(attachment("att-big", bytes)))) + base.finance.transactions))

        store.save(null, saved)

        val limit = 512 * 1024
        for (table in listOf("ledger_records", "sync_records")) {
            val largest = scalarLong("SELECT COALESCE(MAX(LENGTH(recordKey) + LENGTH(listKey) + LENGTH(ciphertext)), 0) FROM $table")
            assertTrue("expected every $table row <= $limit chars, actual largest $largest", largest <= limit)
        }
        for (table in listOf("ledger_settings", "sync_settings")) {
            val largest = scalarLong("SELECT COALESCE(MAX(LENGTH(ciphertext)), 0) FROM $table")
            assertTrue("expected the $table row <= $limit chars, actual $largest", largest <= limit)
        }
        // One file per attachment: the big one plus those already in the realistic ledger; no spill file is needed.
        val attachmentCount = saved.finance.transactions.sumOf { it.attachments.size } +
            saved.finance.groups.sumOf { group -> group.expenses.sumOf { it.attachments.size } } +
            saved.finance.investmentEntries.sumOf { it.attachments.size }
        assertEquals("expected $attachmentCount attachment files, actual ${files.list().size}", attachmentCount, files.list().size)
    }

    @Test
    fun test_removed_attachment_file_is_deleted_after_save() {
        // Contract acceptance 4: a removed attachment's file is deleted after the save; the record row stays.
        val withFile = transaction("tx-receipt", attachments = listOf(attachment("att-r", Random(7).nextBytes(20_000))))
        val before = StoredLedger(FinanceState(transactions = listOf(withFile, transaction("tx-other"))), LocalSyncState())
        store.save(null, before)
        assertEquals("expected 1 file after first save, actual ${files.list().size}", 1, files.list().size)
        val after = before.copy(finance = before.finance.copy(
            transactions = listOf(withFile.copy(attachments = emptyList())) + before.finance.transactions.filterNot { it.id == withFile.id }))

        store.save(before, after)

        assertTrue("expected no attachment file after removal, actual ${files.list()}", files.list().isEmpty())
        assertEquals("expected the transaction kept without its attachment", after, store.load())
    }

    @Test
    fun test_unchanged_attachment_is_not_rewritten_when_its_record_is_edited() {
        // Contract Rows: each attachment is written once to its own file; editing the record's note writes no file.
        val withFile = transaction("tx-receipt", attachments = listOf(attachment("att-r", Random(8).nextBytes(30_000))))
        val before = StoredLedger(FinanceState(transactions = listOf(transaction("tx-other"), withFile)), LocalSyncState())
        val first = store.save(null, before)
        val filesAfterFirst = files.snapshot()
        val after = before.copy(finance = before.finance.copy(
            transactions = listOf(withFile.copy(note = "Edited note")) + before.finance.transactions.filterNot { it.id == withFile.id }))

        val report = store.save(before, after)

        assertEquals("expected filesWritten 1 on the first save, actual ${first.filesWritten}", 1, first.filesWritten)
        assertEquals("expected filesWritten 0 on edit, actual ${report.filesWritten}", 0, report.filesWritten)
        assertEquals("expected rowsWritten 1 on edit, actual ${report.rowsWritten}", 1, report.rowsWritten)
        assertEquals("expected the attachment file untouched", filesAfterFirst, files.snapshot())
        assertEquals("expected the edited record with its attachment", after, store.load())
    }

    // ---------------------------------------------------------------- 6. Unreadable data

    @Test
    fun test_missing_attachment_file_makes_load_throw_and_overwrites_nothing() {
        // Contract acceptance 6: a referenced file that is missing makes load() throw LedgerStoreException; it never drops the attachment.
        val saved = StoredLedger(FinanceState(transactions = listOf(transaction("tx-r", attachments = listOf(attachment("att-r", Random(9).nextBytes(10_000)))))), LocalSyncState())
        store.save(null, saved)
        val rowsBefore = dumpAll()
        val removedFiles = files.snapshot()
        files.contents.clear()

        assertThrows(LedgerStoreException::class.java) { LedgerStore(database, cipher, files).load() }

        assertEquals("expected every row unchanged after the failed load", rowsBefore, dumpAll())
        assertTrue("expected the store not to write files during a failed load, actual ${files.list()}", files.list().isEmpty())
        files.contents.putAll(removedFiles)
        assertEquals("expected the ledger to load in full once the file is back", saved, store.load())
    }

    @Test
    fun test_tampered_record_ciphertext_makes_load_throw_and_overwrites_nothing() {
        // Contract acceptance 6: an undecryptable row makes load() throw LedgerStoreException; never a partial ledger.
        store.save(null, realisticLedger())
        val key = scalarString("SELECT recordKey FROM ledger_records ORDER BY recordKey LIMIT 1")
        val original = scalarString("SELECT ciphertext FROM ledger_records WHERE recordKey = '${key.replace("'", "''")}'")
        val middle = original.length / 2
        val tampered = original.substring(0, middle) + (if (original[middle] == 'A') 'B' else 'A') + original.substring(middle + 1)
        database.openHelper.writableDatabase.execSQL("UPDATE ledger_records SET ciphertext = ? WHERE recordKey = ?", arrayOf<Any?>(tampered, key))
        val rowsBefore = dumpAll()

        assertThrows(LedgerStoreException::class.java) { LedgerStore(database, cipher, files).load() }

        assertEquals("expected every row unchanged after the failed load", rowsBefore, dumpAll())
    }

    // ---------------------------------------------------------------- 7. Failed saves

    @Test
    fun test_cipher_failure_during_save_leaves_every_row_as_before() {
        // Contract acceptance 7: a save that throws changes no row (rollback); the previous ledger still loads.
        val before = realisticLedger()
        store.save(null, before)
        val rowsBefore = dumpAll()
        val filesBefore = files.snapshot()
        val after = before.copy(finance = before.finance.copy(
            ownerName = "Changed",
            transactions = List(5) { transaction(id("fail-tx", it)) } + before.finance.transactions.drop(1)
        ), sync = before.sync.copy(pending = before.sync.pending + op(77, "transaction", "fail-tx-0000")))
        val failing = LedgerStore(database, FailingCipher(cipher, failOnEncryptCall = 3), files)

        val result = runCatching { failing.save(before, after) }

        assertTrue("expected the save to throw, actual ${result.getOrNull()}", result.isFailure)
        assertEquals("expected every row unchanged after the failed save", rowsBefore, dumpAll())
        assertEquals("expected attachment files unchanged after the failed save", filesBefore, files.snapshot())
        assertEquals("expected the previous ledger to load", before, LedgerStore(database, cipher, files).load())
    }

    @Test
    fun test_exception_after_save_inside_the_transaction_rolls_back_every_row() {
        // Contract acceptance 7 + inTransaction: an exception later in the same transaction undoes the save; a retry still works.
        val before = realisticLedger()
        store.save(null, before)
        val rowsBefore = dumpAll()
        val after = before.copy(finance = before.finance.copy(
            transactions = listOf(transaction("tx-rolled-back")) + before.finance.transactions.drop(1),
            budgets = before.finance.budgets.drop(1)
        ))

        val result = runCatching {
            store.inTransaction {
                store.save(before, after)
                throw IllegalStateException("injected failure after save")
            }
        }

        assertTrue("expected inTransaction to rethrow", result.exceptionOrNull() is IllegalStateException)
        assertEquals("expected every row unchanged after rollback", rowsBefore, dumpAll())
        assertEquals("expected the previous ledger to load", before, LedgerStore(database, cipher, files).load())
        store.save(before, after)
        assertEquals("expected a retried save to land in full", after, LedgerStore(database, cipher, files).load())
    }

    // ---------------------------------------------------------------- 5. One-time move

    @Test
    fun test_move_from_snapshot_deletes_the_block_and_loads_the_moved_ledger() {
        // Contract acceptance 5: the move succeeds, deletes app_snapshot, and a second start loads the rows (load() non-null).
        val decoded = realisticLedger()
        database.snapshots().save(snapshotRow(decoded))
        assertNull("expected load() null before the move, so the app moves once", store.load())

        val result = store.moveFromSnapshot(decoded)

        assertEquals("expected MoveResult.Moved, actual $result", MoveResult.Moved, result)
        assertNull("expected the app_snapshot row deleted", database.snapshots().load())
        val secondStart = LedgerStore(database, cipher, files).load()
        assertNotNull("expected load() non-null on the next start, so no second move", secondStart)
        assertEquals("expected the moved ledger to equal the decoded block", decoded, secondStart)
    }

    @Test
    fun test_move_with_failing_cipher_keeps_the_block_and_leaves_no_rows_or_files() {
        // Contract acceptance 5 + move step 3-4: anything throws -> Kept, app_snapshot untouched, no new rows, written files deleted.
        val decoded = realisticLedger()
        val row = snapshotRow(decoded)
        database.snapshots().save(row)
        val failing = LedgerStore(database, FailingCipher(cipher, failDecrypt = true), files)

        val result = failing.moveFromSnapshot(decoded)

        assertTrue("expected MoveResult.Kept, actual $result", result is MoveResult.Kept)
        assertEquals("expected app_snapshot unchanged", row, database.snapshots().load())
        assertNoNewRows()
        assertTrue("expected no attachment file left after a failed move, actual ${files.list()}", files.list().isEmpty())
        assertNull("expected load() null so the next start tries the move again", store.load())
    }

    @Test
    fun test_move_with_read_back_mismatch_keeps_the_block_and_leaves_no_rows_or_files() {
        // Contract acceptance 5 + move step 2-4: a read-back that differs from the decoded block -> Kept, nothing new stays.
        val decoded = realisticLedger()
        val row = snapshotRow(decoded)
        database.snapshots().save(row)
        val altering = LedgerStore(database, FailingCipher(cipher, alterOnDecrypt = "Weekend groceries" to "Weekend grocerie5"), files)

        val result = altering.moveFromSnapshot(decoded)

        assertTrue("expected MoveResult.Kept on a read-back mismatch, actual $result", result is MoveResult.Kept)
        assertEquals("expected app_snapshot unchanged", row, database.snapshots().load())
        assertNoNewRows()
        assertTrue("expected no attachment file left after a failed move, actual ${files.list()}", files.list().isEmpty())
    }

    // ---------------------------------------------------------------- 8. Migration 5 -> 6 -> 7

    @Test
    fun test_history_keeps_earlier_versions_newest_first_and_encrypted() {
        val first = com.venusta.app.RecordChange("TRANSACTION", "SELF", "tx-1", "{\"amountMinor\":1}", "{\"amountMinor\":2}")
        val second = first.copy(before = first.after, after = null)
        store.saveHistory(listOf(first), 1_000)
        store.saveHistory(listOf(second, first.copy(id = "tx-new", before = null)), 2_000)
        assertEquals(listOf(2_000L to second, 1_000L to first), store.history("TRANSACTION", "SELF", "tx-1"))
        assertTrue("a created record has no earlier version", store.history("TRANSACTION", "SELF", "tx-new").isEmpty())
        val raw = database.openHelper.readableDatabase.query("SELECT ciphertext FROM record_history").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        assertTrue("expected no plain record text in history rows", raw.none { "amountMinor" in it })
        store.clearHistory()
        assertTrue(store.history("TRANSACTION", "SELF", "tx-1").isEmpty())
    }

    @Test
    fun test_migration_5_to_8_keeps_the_app_snapshot_row_and_adds_the_record_totals_and_history_tables() {
        // Contract acceptance 8: a version 5 database with an app_snapshot row opens at the current version (7) and keeps the row.
        val context = RuntimeEnvironment.getApplication()
        resetDatabaseSingleton()
        val path = context.getDatabasePath("venusta.db")
        path.parentFile?.mkdirs()
        context.deleteDatabase("venusta.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path.path, null as android.database.sqlite.SQLiteDatabase.CursorFactory?).use { v5 ->
            VERSION_5_SCHEMA.forEach(v5::execSQL)
            v5.execSQL(
                "INSERT INTO app_snapshot (id, financeStateJson, syncStateJson, financeStateCiphertext, syncStateCiphertext) VALUES (1, 'encrypted', 'encrypted', 'finance-ct-v5', 'sync-ct-v5')"
            )
            v5.version = 5
        }

        // The app's database refuses the main thread (no allowMainThreadQueries), so open it on a worker thread.
        onWorkerThread {
        val migrated = FinanceDatabase.get(context)
        try {
            val row = migrated.snapshots().load()
            assertEquals("expected the version 5 snapshot row to survive",
                AppSnapshot(1, "encrypted", "encrypted", "finance-ct-v5", "sync-ct-v5"), row)
            val tables = migrated.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
            for (table in listOf("app_snapshot", "ledger_records", "ledger_settings", "sync_records", "sync_settings", "ledger_totals", "record_history")) {
                assertTrue("expected table $table after migration, actual $tables", table in tables)
            }
            assertEquals("expected database version 8", 8, migrated.openHelper.readableDatabase.version)
            assertNull("expected no saved totals yet, so the app builds them", LedgerStore(migrated, cipher, files).loadTotals())
            assertNull("expected no ledger rows yet, so the app runs the move", LedgerStore(migrated, cipher, files).load())
        } finally {
            migrated.close()
            resetDatabaseSingleton()
            context.deleteDatabase("venusta.db")
        }
        }
    }

    /** Runs block on a new thread and rethrows anything it throws, so assertion failures still fail the test. */
    private fun onWorkerThread(block: () -> Unit) {
        var failure: Throwable? = null
        val worker = Thread { try { block() } catch (error: Throwable) { failure = error } }
        worker.start()
        worker.join()
        failure?.let { throw it }
    }

    // ---------------------------------------------------------------- Monthly totals rows (slice 3)

    @Test
    fun test_totals_round_trip_and_an_edit_writes_only_the_changed_account_months() {
        val before = com.venusta.app.mixedLedgerState()
        val totals = com.venusta.app.LedgerTotals.rebuild(before)
        assertEquals(totals.months().size, store.replaceTotals(totals.months()))
        assertEquals(totals.months().toSet(), store.loadTotals()!!.toSet())

        val edited = before.transactions.first { it.id == "t-food" }.copy(amountMinor = 2_222, account = "Cash", category = "Transport", epochDay = com.venusta.app.fixtureDay(1, 20))
        val after = before.copy(transactions = listOf(edited) + before.transactions.filterNot { it.id == "t-food" })
        val update = totals.update(before, after)
        val keysBefore = database.ledgerRows().allTotals().associate { it.totalsKey to it.ciphertext }
        store.saveTotals(update.change)
        val keysAfter = database.ledgerRows().allTotals().associate { it.totalsKey to it.ciphertext }
        val touched = (keysBefore.keys + keysAfter.keys).count { keysBefore[it] != keysAfter[it] }
        assertTrue("expected at most four totals rows written or deleted, actual $touched", touched in 1..4)
        assertEquals(update.totals.months().toSet(), store.loadTotals()!!.toSet())
    }

    @Test
    fun test_totals_rows_reveal_no_account_name_or_amount() {
        val state = com.venusta.app.mixedLedgerState()
        store.replaceTotals(com.venusta.app.LedgerTotals.rebuild(state).months())
        database.ledgerRows().allTotals().forEach { row ->
            assertTrue("totals key is a hash: ${row.totalsKey}", row.totalsKey.matches(Regex("t:[0-9a-f]{32}")))
            assertFalse("ciphertext holds no plaintext JSON", row.ciphertext.contains("days"))
        }
    }

    @Test
    fun test_unreadable_totals_load_as_null_so_the_app_rebuilds_them_and_the_ledger_still_loads() {
        val ledger = realisticLedger()
        store.save(null, ledger)
        store.replaceTotals(com.venusta.app.LedgerTotals.rebuild(ledger.finance).months())
        database.ledgerRows().upsertTotals(listOf(LedgerTotalsRow("t:broken", "not a ciphertext")))
        assertNull(store.loadTotals())
        assertEquals(ledger, store.load())
    }

    @Test
    fun test_a_failed_transaction_rolls_back_the_totals_rows_with_the_records() {
        val before = com.venusta.app.mixedLedgerState()
        val totals = com.venusta.app.LedgerTotals.rebuild(before)
        store.replaceTotals(totals.months())
        val rowsBefore = database.ledgerRows().allTotals().toSet()
        val after = before.copy(transactions = before.transactions.drop(1))
        assertThrows(IllegalStateException::class.java) {
            store.inTransaction {
                store.saveTotals(totals.update(before, after).change)
                throw IllegalStateException("injected failure after the totals were written")
            }
        }
        assertEquals(rowsBefore, database.ledgerRows().allTotals().toSet())
    }

    // ---------------------------------------------------------------- Safety: no plaintext in keys or file names

    @Test
    fun test_keys_file_names_and_ciphertexts_reveal_no_typed_text_or_amounts() {
        // Contract Rows + Errors and safety: no plaintext ledger data in a key, listKey, file name, or ciphertext.
        val markers = listOf("MARKERNOTEQX", "MARKERCATQX", "MARKERGROUPQX", "MARKERFILEQX", "MARKERPERSONQX", "987654321")
        val finance = FinanceState(
            transactions = listOf(transaction("tx-m", amountMinor = 987_654_321, category = "MARKERCATQX", note = "MARKERNOTEQX",
                attachments = listOf(attachment("att-m", Random(10).nextBytes(1_000)).copy(fileName = "MARKERFILEQX.pdf")))),
            budgets = listOf(Budget("MARKERCATQX", 987_654_321)),
            categories = listOf(LedgerCategory("cat-m", "MARKERCATQX", TransactionType.EXPENSE)),
            groups = listOf(FriendGroup("grp-m", "MARKERGROUPQX", listOf("You", "MARKERPERSONQX"),
                expenses = listOf(sharedExpense("exp-m").copy(title = "MARKERNOTEQX", paidBy = "MARKERPERSONQX")))),
            loans = listOf(loan("loan-m").copy(counterparty = "MARKERPERSONQX", note = "MARKERNOTEQX"))
        )
        store.save(null, StoredLedger(finance, LocalSyncState(pending = listOf(op(1, "transaction", "tx-m").copy(payloadJson = "{\"note\":\"MARKERNOTEQX\"}")))))

        val visible = mutableListOf<String>()
        for (table in listOf("ledger_records", "sync_records")) {
            database.openHelper.readableDatabase.query("SELECT recordKey, listKey, ciphertext FROM $table").use { c ->
                while (c.moveToNext()) visible += listOf(c.getString(0), c.getString(1), c.getString(2))
            }
        }
        for (table in listOf("ledger_settings", "sync_settings")) {
            database.openHelper.readableDatabase.query("SELECT ciphertext FROM $table").use { c -> while (c.moveToNext()) visible += c.getString(0) }
        }
        visible += files.list()
        for (marker in markers) {
            val leaks = visible.filter { it.contains(marker) }
            assertTrue("expected no stored key, file name or ciphertext to contain '$marker', actual ${leaks.take(3)}", leaks.isEmpty())
        }
    }

    // ---------------------------------------------------------------- Large values (added by the slice owner)

    @Test
    fun test_pending_operation_carrying_a_five_megabyte_attachment_round_trips_and_no_row_exceeds_512_kb() {
        // Decision "Large values": an initial-upload operation whose payloadJson holds a whole entity with attachment base64.
        val bytes = Random(14).nextBytes(5 * 1024 * 1024)
        val entity = transaction("tx-upload", attachments = listOf(attachment("att-upload", bytes)))
        val big = op(1, "TRANSACTION", "tx-upload").copy(payloadJson = JSON.encodeToString(entity))
        val base = realisticLedger()
        val saved = base.copy(sync = base.sync.copy(pending = base.sync.pending + big, held = base.sync.held + HeldOperation(big.copy(operationId = "op-held-big"), "conflict")))

        store.save(null, saved)
        val loaded = LedgerStore(database, cipher, files).load()

        assertEquals("expected the large pending and held operations to round-trip", saved, loaded)
        val limit = 512 * 1024
        for (table in listOf("ledger_records", "sync_records")) {
            val largest = scalarLong("SELECT COALESCE(MAX(LENGTH(recordKey) + LENGTH(listKey) + LENGTH(ciphertext)), 0) FROM $table")
            assertTrue("expected every $table row <= $limit chars, actual largest $largest", largest <= limit)
        }
        for (table in listOf("ledger_settings", "sync_settings")) {
            val largest = scalarLong("SELECT COALESCE(MAX(LENGTH(ciphertext)), 0) FROM $table")
            assertTrue("expected the $table row <= $limit chars, actual $largest", largest <= limit)
        }
        assertEquals("expected 2 attachments + 2 large-value files, actual ${files.list().size}", 4, files.list().size)
    }

    @Test
    fun test_rewriting_or_removing_a_large_operation_replaces_its_file_and_leaves_no_orphan() {
        // Decision "Large values": a rewrite writes a new file (never over the committed one) and deletes the old after commit.
        val bigPayload = "{\"blob\":\"" + "x".repeat(400 * 1024) + "\"}"
        val first = StoredLedger(FinanceState(), LocalSyncState(pending = listOf(op(1, "TRANSACTION", "tx-1").copy(payloadJson = bigPayload))))
        store.save(null, first)
        val filesAfterFirst = files.list()
        assertEquals("expected 1 large-value file, actual $filesAfterFirst", 1, filesAfterFirst.size)

        val second = first.copy(sync = first.sync.copy(pending = listOf(first.sync.pending.single().copy(payloadJson = bigPayload.replace("x\"", "y\"")))))
        store.save(first, second)

        assertEquals("expected exactly 1 large-value file after the rewrite, actual ${files.list()}", 1, files.list().size)
        assertTrue("expected the rewrite to use a new file name", files.list().intersect(filesAfterFirst).isEmpty())
        assertEquals("expected the rewritten operation to load", second, LedgerStore(database, cipher, files).load())

        val third = second.copy(sync = second.sync.copy(pending = emptyList()))
        store.save(second, third)
        assertTrue("expected no file after the operation is removed, actual ${files.list()}", files.list().isEmpty())
        assertEquals("expected the empty outbox to load", third, store.load())
    }

    @Test
    fun test_failed_save_deletes_the_files_it_wrote_and_keeps_committed_files() {
        // Decision: a failed save deletes the files it wrote that no committed row refers to; committed files stay.
        val before = StoredLedger(FinanceState(transactions = listOf(transaction("tx-old", attachments = listOf(attachment("att-old", Random(15).nextBytes(8_000)))))), LocalSyncState())
        store.save(null, before)
        val filesBefore = files.snapshot()
        val added = transaction("tx-new", attachments = listOf(attachment("att-new", Random(16).nextBytes(8_000))))
        val after = before.copy(finance = before.finance.copy(transactions = listOf(added)))
        val failing = LedgerStore(database, FailingCipher(cipher, failOnEncryptCall = 2), files)

        val result = runCatching { failing.save(before, after) }

        assertTrue("expected the save to throw", result.isFailure)
        assertEquals("expected only the committed attachment file, unchanged", filesBefore, files.snapshot())
        assertEquals("expected the previous ledger to load", before, LedgerStore(database, cipher, files).load())
    }

    // ================================================================ helpers

    private fun count(table: String): Int = scalarLong("SELECT COUNT(*) FROM $table").toInt()

    private fun scalarLong(sql: String): Long = database.openHelper.readableDatabase.query(sql).use { c ->
        check(c.moveToFirst()) { "no result for $sql" }
        c.getLong(0)
    }

    private fun scalarString(sql: String): String = database.openHelper.readableDatabase.query(sql).use { c ->
        check(c.moveToFirst()) { "no result for $sql" }
        c.getString(0)
    }

    private fun dump(table: String): List<List<String?>> = database.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY 1").use { c ->
        val rows = mutableListOf<List<String?>>()
        while (c.moveToNext()) rows += (0 until c.columnCount).map { c.getString(it) }
        rows
    }

    private fun dumpAll(): Map<String, List<List<String?>>> =
        listOf("ledger_records", "ledger_settings", "sync_records", "sync_settings", "app_snapshot").associateWith(::dump)

    private fun assertNoNewRows() {
        for (table in listOf("ledger_records", "ledger_settings", "sync_records", "sync_settings")) {
            assertEquals("expected 0 rows in $table after a failed move, actual ${count(table)}", 0, count(table))
        }
    }

    private fun snapshotRow(ledger: StoredLedger) = AppSnapshot(
        financeStateJson = "encrypted",
        syncStateJson = "encrypted",
        financeStateCiphertext = cipher.encrypt(JSON.encodeToString(ledger.finance)),
        syncStateCiphertext = cipher.encrypt(JSON.encodeToString(ledger.sync))
    )

    private fun resetDatabaseSingleton() {
        FinanceDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    /** JVM AES-GCM with a key made in the test: random 12-byte IV, IV + ciphertext + tag, Base64. */
    private class JvmAesGcmCipher : RecordCipher {
        private val key = SecretKeySpec(ByteArray(32) { (it * 7 + 3).toByte() }, "AES")
        private val random = SecureRandom()

        override fun encrypt(plain: String): String {
            val iv = ByteArray(12).also(random::nextBytes)
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return Base64.getEncoder().encodeToString(iv + aes.doFinal(plain.toByteArray(Charsets.UTF_8)))
        }

        override fun decrypt(cipher: String): String {
            val packed = Base64.getDecoder().decode(cipher)
            require(packed.size > 12) { "ciphertext too short" }
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            return aes.doFinal(packed.copyOfRange(12, packed.size)).toString(Charsets.UTF_8)
        }
    }

    /** Wraps the real cipher to inject a failure on the Nth encrypt, on every decrypt, or a changed plaintext on decrypt. */
    private class FailingCipher(
        private val delegate: RecordCipher,
        private val failOnEncryptCall: Int? = null,
        private val failDecrypt: Boolean = false,
        private val alterOnDecrypt: Pair<String, String>? = null
    ) : RecordCipher {
        private var encryptCalls = 0

        override fun encrypt(plain: String): String {
            encryptCalls++
            if (failOnEncryptCall != null && encryptCalls >= failOnEncryptCall) throw IllegalStateException("injected encrypt failure")
            return delegate.encrypt(plain)
        }

        override fun decrypt(cipher: String): String {
            if (failDecrypt) throw IllegalStateException("injected decrypt failure")
            val plain = delegate.decrypt(cipher)
            return alterOnDecrypt?.let { (from, to) -> plain.replace(from, to) } ?: plain
        }
    }

    private class MemoryAttachmentFiles : AttachmentFiles {
        val contents = linkedMapOf<String, String>()
        override fun write(name: String, ciphertext: String) { contents[name] = ciphertext }
        override fun read(name: String): String? = contents[name]
        override fun delete(name: String) { contents.remove(name) }
        override fun list(): Set<String> = contents.keys.toSet()
        fun snapshot(): Map<String, String> = LinkedHashMap(contents)
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val DAY: Long = LocalDate.of(2026, 3, 14).toEpochDay()
        val OLD_DAY: Long = LocalDate.of(2016, 1, 4).toEpochDay()
        const val CREATED_AT = 1_773_446_400_000L

        fun id(prefix: String, n: Int) = "$prefix-%04d".format(n)

        fun attachment(attachmentId: String, bytes: ByteArray) = EntryAttachment(
            attachmentId, "$attachmentId.jpg", "image/jpeg", bytes.size.toLong(), Base64.getEncoder().encodeToString(bytes)
        )

        fun transaction(
            transactionId: String,
            amountMinor: Long = 1_250,
            epochDay: Long = DAY,
            category: String = "Food",
            note: String = "",
            attachments: List<EntryAttachment> = emptyList()
        ) = Transaction(
            id = transactionId, amountMinor = amountMinor, type = TransactionType.EXPENSE, category = category,
            account = DEFAULT_BANK_ACCOUNT_ID, epochDay = epochDay, note = note, attachments = attachments
        )

        /** Newest first, oldest (2016) last, as the app keeps them. */
        fun manyTransactions(size: Int) = List(size) { i ->
            Transaction(
                id = id("tx", size - i), amountMinor = 100L + (i % 977), type = if (i % 9 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                category = expenseCategories[i % expenseCategories.size], account = DEFAULT_BANK_ACCOUNT_ID,
                epochDay = OLD_DAY + (size - i) / 3, note = if (i % 5 == 0) "Note $i" else "", minuteOfDay = i % 1_440
            )
        }

        fun loan(loanId: String) = Loan(loanId, "Ravi", LoanDirection.BORROWED, 500_000, DEFAULT_BANK_ACCOUNT_ID, OLD_DAY)

        fun loanPayment(n: Int) = LoanPayment(id("lp", n), "loan-1", 10_000, 9_000, 1_000, DEFAULT_BANK_ACCOUNT_ID, DAY + n % 300)

        fun sharedExpense(expenseId: String) = SharedExpense(expenseId, "Dinner", 6_000, "You", listOf("You", "Meera"), DAY)

        fun op(n: Int, entityType: String, entityId: String) = PendingOperation(
            operationId = id("op", n), entityType = entityType, entityId = entityId, action = "upsert",
            scopeType = "user", scopeId = "user-1", payloadJson = "{\"id\":\"$entityId\"}", baseVersion = n.toLong(),
            createdAtMillis = CREATED_AT + n
        )

        fun smallLedger() = StoredLedger(
            FinanceState(
                transactions = List(20) { transaction(id("s-tx", 20 - it)) },
                loans = listOf(loan("loan-1")),
                loanPayments = List(6) { loanPayment(it) },
                groups = listOf(
                    FriendGroup("grp-a", "Flat", listOf("You", "Meera"), expenses = List(4) { sharedExpense(id("a-exp", it)) },
                        settlements = List(3) { Settlement(id("a-set", it), "Meera", "You", 1_000L + it, DAY) }),
                    FriendGroup("grp-b", "Trip", listOf("You", "Arun"), expenses = List(2) { sharedExpense(id("b-exp", it)) })
                )
            ),
            LocalSyncState(cursor = 12, pending = listOf(op(3, "transaction", "s-tx-0003"), op(1, "transaction", "s-tx-0001")))
        )

        /** Every list kind, settings changed from defaults, two groups, two attachments, a full sync state. IDs deliberately unsorted. */
        fun realisticLedger(): StoredLedger {
            val receipt = attachment("att-receipt", Random(1).nextBytes(2_048))
            val bill = attachment("att-bill", Random(2).nextBytes(4_096))
            val finance = FinanceState(
                schemaVersion = 3,
                ownerName = "Asha",
                currencyCode = "INR",
                monthStartDay = 5,
                baseTheme = AppBaseTheme.DARK,
                colorTheme = AppColorTheme.OCEAN,
                homePanels = HomePanelPreferences(showLoans = false, showSpendingChart = false),
                privacy = PrivacyPreferences(appLockEnabled = true, blockScreenshots = true, relockAfterSeconds = 60),
                invoiceScanMode = InvoiceScanMode.LOCAL_VISION_AI,
                financialAccounts = FinanceState.defaultFinancialAccounts +
                    FinancialAccount("acc-wallet", "Travel wallet", FinancialAccountType.DIGITAL_WALLET, openingBalanceMinor = 5_000, openingEpochDay = OLD_DAY),
                transactions = listOf(
                    Transaction("tx-c", 1_760, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, DAY, "Weekend groceries",
                        expenseSetId = "set-2", attachments = listOf(receipt),
                        lineItems = listOf(TransactionLineItem("li-2", "Milk", 420, "Food"), TransactionLineItem("li-1", "Bus", 1_340, "Transport")),
                        minuteOfDay = 615, paymentMethod = "UPI"),
                    Transaction("tx-a", 250_000, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, DAY - 10),
                    Transaction("tx-b", 899, TransactionType.EXPENSE, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, OLD_DAY,
                        scheduledPaymentId = "sch-2", scheduledDueEpochDay = OLD_DAY)
                ),
                categories = FinanceState.defaultCategories + LedgerCategory("cat-pets", "Pets", TransactionType.EXPENSE, active = false),
                budgets = listOf(Budget("Travel", 10_000), Budget("Food", 45_000), Budget("Fun", 5_000)),
                groups = listOf(
                    FriendGroup("grp-z", "Flat", listOf("You", "Meera", "Arun"),
                        memberAccounts = listOf(GroupMemberAccount("u-2", "meera", "Meera")),
                        expenses = listOf(
                            SharedExpense("exp-3", "Electricity", 3_000, "Meera", listOf("You", "Meera", "Arun"), DAY, attachments = listOf(bill),
                                paidByUserId = "u-2", participantUserIds = listOf("u-1", "u-2")),
                            SharedExpense("exp-1", "Rent", 90_000, "You", listOf("You", "Meera", "Arun"), DAY - 30),
                            SharedExpense("exp-2", "Salary split", 1_000, "Arun", listOf("You", "Arun"), DAY - 2, type = TransactionType.INCOME)
                        ),
                        settlements = listOf(
                            Settlement("set-b", "Arun", "You", 30_000, DAY - 1, account = "acc-wallet"),
                            Settlement("set-a", "Meera", "You", 1_000, DAY - 5, fromUserId = "u-2", toUserId = "u-1")
                        )),
                    FriendGroup("grp-a", "Goa trip", listOf("You", "Kiran"),
                        expenses = listOf(
                            SharedExpense("exp-9", "Hotel", 24_000, "Kiran", listOf("You", "Kiran"), DAY - 40),
                            SharedExpense("exp-8", "Taxi", 1_500, "You", listOf("You", "Kiran"), DAY - 41)
                        ),
                        settlements = listOf(Settlement("set-c", "You", "Kiran", 11_250, DAY - 20)))
                ),
                expenseSets = listOf(ExpenseSet("set-2", "Home", "Groceries"), ExpenseSet("set-1", "Trip")),
                transfers = listOf(
                    AccountTransfer("tr-2", 5_000, DEFAULT_BANK_ACCOUNT_ID, "acc-wallet", DAY - 3, "Top up"),
                    AccountTransfer("tr-1", 20_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_SAVINGS_ACCOUNT_ID, DAY - 9)
                ),
                loans = listOf(
                    Loan("loan-2", "Bank EMI", LoanDirection.BORROWED, 1_000_000, DEFAULT_BANK_ACCOUNT_ID, OLD_DAY, planType = LoanPlanType.EMI,
                        annualInterestBps = 950, termMonths = 60, dueDay = 5, monthlyPaymentMinor = 21_000, purpose = LoanPurpose.VEHICLE),
                    Loan("loan-1", "Ravi", LoanDirection.LENT, 50_000, DEFAULT_CASH_ACCOUNT_ID, DAY - 60, planType = LoanPlanType.CUSTOM,
                        customRepayments = listOf(PlannedLoanPayment("plp-2", DAY + 30, 25_000), PlannedLoanPayment("plp-1", DAY + 60, 25_000)))
                ),
                loanPayments = listOf(
                    LoanPayment("lp-3", "loan-2", 21_000, 19_000, 2_000, DEFAULT_BANK_ACCOUNT_ID, DAY - 5),
                    LoanPayment("lp-1", "loan-2", 21_000, 18_900, 2_100, DEFAULT_BANK_ACCOUNT_ID, DAY - 35, origin = LoanPaymentOrigin.HISTORICAL_RECONCILIATION),
                    LoanPayment("lp-2", "loan-1", 25_000, 25_000, 0, DEFAULT_CASH_ACCOUNT_ID, DAY - 1, affectsCashBalance = false)
                ),
                scheduledPayments = listOf(
                    ScheduledPayment("sch-2", "Phone bill", 899, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, OLD_DAY, completedDueEpochDays = listOf(OLD_DAY, OLD_DAY + 30)),
                    ScheduledPayment("sch-1", "Gym", 2_000, "Health", DEFAULT_BANK_ACCOUNT_ID, DAY - 90, intervalUnit = ScheduleIntervalUnit.WEEKS, active = false)
                ),
                investments = listOf(
                    Investment("inv-2", "Cafe", InvestmentKind.STARTUP, ownershipBps = 2_500, startEpochDay = DAY - 200, ledgerScope = BusinessLedgerScope.OWNERS_SHARE),
                    Investment("inv-1", "Index fund", InvestmentKind.PASSIVE, startEpochDay = OLD_DAY)
                ),
                investmentAccounts = listOf(
                    InvestmentAccount("ia-2", "inv-2", "Cafe bank", InvestmentAccountType.BANK),
                    InvestmentAccount("ia-1", "inv-2", "Till", InvestmentAccountType.CASH, active = false)
                ),
                investmentEntries = listOf(
                    InvestmentEntry("ie-3", "inv-2", InvestmentEntryType.OPERATING_EXPENSE, 7_000, "Supplies", investmentAccountId = "ia-2", epochDay = DAY - 4),
                    InvestmentEntry("ie-1", "inv-2", InvestmentEntryType.CONTRIBUTION, 100_000, "Capital", personalAccountId = DEFAULT_BANK_ACCOUNT_ID,
                        investmentAccountId = "ia-2", epochDay = DAY - 200),
                    InvestmentEntry("ie-2", "inv-1", InvestmentEntryType.DIVIDEND, 1_200, "Dividend", personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = DAY - 15)
                ),
                investmentValuations = listOf(
                    InvestmentValuation("iv-2", "inv-1", 130_000, DAY),
                    InvestmentValuation("iv-1", "inv-2", 90_000, DAY - 30, "Estimate")
                ),
                exchangeRates = listOf(
                    ExchangeRate("xr-2", DAY, "EUR", "INR", "92.1", "Card statement"),
                    ExchangeRate("xr-1", DAY - 40, "EUR", "INR", "90.25")
                )
            )
            val sync = LocalSyncState(
                cursor = 4_821,
                pending = listOf(
                    op(5, "transaction", "tx-c"), op(2, "budget", "budget-food"), op(9, "group_expense", "exp-3"),
                    op(1, "transfer", "tr-2"), op(7, "loan_payment", "lp-3")
                ),
                initialUploadQueued = true,
                entityVersions = mapOf(
                    "user/user-1/transaction/tx-a" to 3L, "user/user-1/transaction/tx-b" to 1L,
                    "group/grp-z/group_expense/exp-1" to 12L, "group/grp-z/settlement/set-a" to 2L,
                    "group/grp-a/group_expense/exp-9" to 4L, "user/user-1/loan/loan-2" to 7L
                ),
                held = listOf(
                    HeldOperation(op(4, "settlement", "set-b"), "forbidden"),
                    HeldOperation(op(3, "group_expense", "exp-8"), "conflict")
                )
            )
            return StoredLedger(finance, sync)
        }

        /** Version 5 schema, as the existing migrations 1->5 leave it. */
        val VERSION_5_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS app_snapshot (id INTEGER NOT NULL, financeStateJson TEXT NOT NULL, syncStateJson TEXT NOT NULL, financeStateCiphertext TEXT, syncStateCiphertext TEXT, PRIMARY KEY(id))",
            "CREATE TABLE IF NOT EXISTS assistant_conversations (id TEXT NOT NULL, titleCiphertext TEXT NOT NULL, createdAtMillis INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL, closedAtMillis INTEGER, PRIMARY KEY(id))",
            "CREATE INDEX IF NOT EXISTS index_assistant_conversations_updatedAtMillis ON assistant_conversations(updatedAtMillis)",
            "CREATE TABLE IF NOT EXISTS assistant_messages (id TEXT NOT NULL, conversationId TEXT NOT NULL, role TEXT NOT NULL, contentCiphertext TEXT NOT NULL, deliveryState TEXT NOT NULL, requestId TEXT, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))",
            "CREATE INDEX IF NOT EXISTS index_assistant_messages_conversationId_createdAtMillis ON assistant_messages(conversationId, createdAtMillis)",
            "CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_messages_requestId ON assistant_messages(requestId)",
            "CREATE TABLE IF NOT EXISTS assistant_pending_confirmations (id TEXT NOT NULL, conversationId TEXT NOT NULL, commandId TEXT NOT NULL, toolName TEXT NOT NULL, argumentsCiphertext TEXT NOT NULL, previewCiphertext TEXT NOT NULL, expiresAtMillis INTEGER NOT NULL, state TEXT NOT NULL, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))",
            "CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_pending_confirmations_commandId ON assistant_pending_confirmations(commandId)",
            "CREATE INDEX IF NOT EXISTS index_assistant_pending_confirmations_conversationId_state ON assistant_pending_confirmations(conversationId, state)",
            "CREATE TABLE IF NOT EXISTS assistant_action_receipts (commandId TEXT NOT NULL, conversationId TEXT NOT NULL, toolName TEXT NOT NULL, argumentsHash TEXT NOT NULL, previewCiphertext TEXT NOT NULL, state TEXT NOT NULL, resultCiphertext TEXT NOT NULL, affectedEntityIds TEXT NOT NULL, reversalCommandId TEXT, createdAtMillis INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL, PRIMARY KEY(commandId))",
            "CREATE INDEX IF NOT EXISTS index_assistant_action_receipts_conversationId_createdAtMillis ON assistant_action_receipts(conversationId, createdAtMillis)",
            "CREATE TABLE IF NOT EXISTS journal_entries (id TEXT NOT NULL, commandId TEXT NOT NULL, descriptionCiphertext TEXT NOT NULL, epochDay INTEGER NOT NULL, createdAtMillis INTEGER NOT NULL, PRIMARY KEY(id))",
            "CREATE UNIQUE INDEX IF NOT EXISTS index_journal_entries_commandId ON journal_entries(commandId)",
            "CREATE TABLE IF NOT EXISTS journal_postings (id TEXT NOT NULL, journalEntryId TEXT NOT NULL, accountRef TEXT NOT NULL, direction TEXT NOT NULL, amountMinor INTEGER NOT NULL, PRIMARY KEY(id))",
            "CREATE INDEX IF NOT EXISTS index_journal_postings_journalEntryId ON journal_postings(journalEntryId)",
            "ALTER TABLE assistant_messages ADD COLUMN savedRecord TEXT",
            "ALTER TABLE assistant_messages ADD COLUMN undoCiphertext TEXT"
        )
    }
}
