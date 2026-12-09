package com.venusta.app.data

import com.venusta.app.MonthKey
import com.venusta.app.MonthTotals
import com.venusta.app.TotalsChange
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Callable

/** Encrypts and decrypts one value. LocalCipher implements it; tests use a JVM AES-GCM key. */
internal interface RecordCipher {
    fun encrypt(plain: String): String
    fun decrypt(cipher: String): String
}

/** The stored ledger cannot be read or decrypted. Nothing was changed. */
internal class LedgerStoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal data class StoredLedger(val finance: FinanceState, val sync: LocalSyncState)

internal data class SaveReport(val rowsWritten: Int, val rowsDeleted: Int, val filesWritten: Int)

internal sealed interface MoveResult {
    data object Moved : MoveResult
    data class Kept(val reason: String) : MoveResult
}

/**
 * Reads and writes the ledger and the sync state as one encrypted row per record.
 *
 * - `ledger_records` / `sync_records`: one row per list item. `listKey` names the list, `position` orders it
 *   (ascending, see [RecordOrder]), `recordKey` is the kind plus a hash of (listKey, ID, occurrence), so keys
 *   reveal no typed text and two records never share a row.
 * - `ledger_settings` / `sync_settings`: the state without its lists.
 * - Attachment data never sits in a row: each attachment is its own encrypted file in [AttachmentFiles], named by
 *   a hash of (recordKey, attachment ID, occurrence). A row whose plaintext is still above 256 KB stores its
 *   ciphertext in a file too (name: hash of the recordKey plus a random version) and keeps the marker `lv1:<name>`.
 * - Files are written inside the transaction before the rows that refer to them. Files that no row refers to any
 *   more are deleted only after the outermost transaction commits. When the transaction fails, files written in it
 *   are deleted, and files that existed before are restored, so files of committed rows are never lost.
 *
 * The store holds no business rules: it saves and loads exactly what it is given.
 */
internal class LedgerStore(
    private val database: FinanceDatabase,
    private val cipher: RecordCipher,
    private val files: AttachmentFiles
) {
    private val rows = database.ledgerRows()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val journal = ThreadLocal<FileJournal?>()

    private val ledgerTable = Table(
        name = "ledger_records",
        positions = rows::ledgerPositions,
        markers = rows::ledgerFileMarkers,
        upsert = { list -> rows.upsertLedgerRecords(list.map { LedgerRecordRow(it.recordKey, it.listKey, it.position, it.ciphertext) }) },
        delete = rows::deleteLedgerRecords,
        all = { rows.allLedgerRecords().map { Row(it.recordKey, it.listKey, it.position, it.ciphertext) } }
    )
    private val syncTable = Table(
        name = "sync_records",
        positions = rows::syncPositions,
        markers = rows::syncFileMarkers,
        upsert = { list -> rows.upsertSyncRecords(list.map { SyncRecordRow(it.recordKey, it.listKey, it.position, it.ciphertext) }) },
        delete = rows::deleteSyncRecords,
        all = { rows.allSyncRecords().map { Row(it.recordKey, it.listKey, it.position, it.ciphertext) } }
    )

    /** null when nothing has been saved in the new format yet. Never returns a partial ledger. */
    fun load(): StoredLedger? = try {
        inTransaction { readAll() }
    } catch (error: LedgerStoreException) {
        throw error
    } catch (error: Exception) {
        throw LedgerStoreException(UNREADABLE, error)
    }

    /** Writes only the differences between [before] and [after] in one transaction. `before == null` replaces everything. */
    fun save(before: StoredLedger?, after: StoredLedger): SaveReport = inTransaction {
        Writer(checkNotNull(journal.get())).run(before, after)
    }

    /** Runs [block] in one Room transaction; saves inside it commit or roll back together with it. */
    fun <T> inTransaction(block: () -> T): T {
        if (journal.get() != null) return block()
        check(!database.inTransaction()) { "Ledger rows are written only through LedgerStore.inTransaction" }
        val fileJournal = FileJournal()
        journal.set(fileJournal)
        val result = try {
            database.runInTransaction(Callable { block() })
        } catch (error: Throwable) {
            journal.remove()
            rollBackFiles(fileJournal)
            throw error
        }
        journal.remove()
        finishFiles(fileJournal)
        return result
    }

    /** The one-time move from app_snapshot: write, read back, compare, and only then delete the old block. */
    fun moveFromSnapshot(decoded: StoredLedger): MoveResult {
        check(journal.get() == null) { "The move must run in its own transaction" }
        return try {
            inTransaction {
                if (rows.ledgerSettings() != null || rows.syncSettings() != null) throw MoveRefused("Ledger rows already exist")
                save(null, decoded)
                val moved = readAll() ?: throw MoveRefused("Nothing was read back")
                if (moved != decoded) throw MoveRefused("The read-back differs from the old block")
                // Issue #36 criterion 8: every balance from the new rows equals the old balance, or the old block stays.
                if (balancesOf(moved.finance) != balancesOf(decoded.finance)) throw MoveRefused("A balance differs from the old block")
                database.snapshots().delete()
            }
            MoveResult.Moved
        } catch (refused: MoveRefused) {
            MoveResult.Kept(refused.message.orEmpty())
        } catch (error: Exception) {
            // Exception messages can quote decoded JSON, so only the type is reported.
            MoveResult.Kept("The move failed: ${error.javaClass.simpleName}")
        }
    }

    /** Every account balance and loan amount still owed, as of the latest date in the ledger. */
    private fun balancesOf(finance: FinanceState): Map<String, Long> {
        val asOf = java.time.LocalDate.ofEpochDay(maxOf(java.time.LocalDate.now().toEpochDay(), com.venusta.app.firstRecordDay(finance) ?: 0L, latestDay(finance)))
        return com.venusta.app.accountBalances(finance, asOf) + finance.loans.associate { "loan:${it.id}" to com.venusta.app.loanOutstandingPrincipal(it, finance) }
    }

    private fun latestDay(finance: FinanceState): Long =
        (finance.transactions.map { it.epochDay } + finance.transfers.map { it.epochDay } + finance.loanPayments.map { it.epochDay }).maxOrNull() ?: 0L

    // ------------------------------------------------------------------ monthly totals

    /**
     * The saved monthly totals, or null when there are none or a row cannot be read or decoded. Totals are derived
     * from the records, so the caller rebuilds them; an unreadable totals row never locks the ledger.
     */
    fun loadTotals(): List<MonthTotals>? = try {
        inTransaction { rows.allTotals() }.takeIf { it.isNotEmpty() }
            ?.map { json.decodeFromString(MonthTotals.serializer(), cipher.decrypt(it.ciphertext)) }
    } catch (_: Exception) {
        null
    }

    /** Writes and deletes the changed account-months, inside the caller's transaction when there is one. Returns rows written. */
    fun saveTotals(change: TotalsChange): Int = inTransaction {
        change.deleted.map(::totalsKey).chunked(IN_LIMIT).forEach { rows.deleteTotals(it) }
        change.written.chunked(IN_LIMIT).forEach { chunk ->
            rows.upsertTotals(chunk.map { LedgerTotalsRow(totalsKey(it.key), cipher.encrypt(json.encodeToString(MonthTotals.serializer(), it))) })
        }
        change.written.size
    }

    /** Replaces every saved total with [all]. */
    fun replaceTotals(all: List<MonthTotals>) = inTransaction {
        rows.clearTotals()
        saveTotals(TotalsChange(all, emptyList(), rebuilt = true))
    }

    /** Keeps the earlier version of each edited or deleted record (M-08), inside the caller's transaction. */
    fun saveHistory(changes: List<com.venusta.app.RecordChange>, changedAtMillis: Long) = inTransaction {
        val replaced = changes.filter { it.before != null }
        if (replaced.isNotEmpty()) rows.insertHistory(replaced.map {
            RecordHistoryRow(recordKey = historyKey(it.type, it.scopeId, it.id), changedAtMillis = changedAtMillis,
                ciphertext = cipher.encrypt(json.encodeToString(com.venusta.app.RecordChange.serializer(), it)))
        })
    }

    fun clearHistory() = inTransaction { rows.clearHistory() }

    /** Earlier versions of one record, newest first, each with the time it was replaced. */
    fun history(type: String, scopeId: String, id: String): List<Pair<Long, com.venusta.app.RecordChange>> = inTransaction {
        rows.history(historyKey(type, scopeId, id)).map { it.changedAtMillis to json.decodeFromString(com.venusta.app.RecordChange.serializer(), cipher.decrypt(it.ciphertext)) }
    }

    private fun historyKey(type: String, scopeId: String, id: String) = "h:" + digest("$type\u0000$scopeId\u0000$id", 32)

    // ------------------------------------------------------------------ reading

    private fun readAll(): StoredLedger? {
        val ledgerSettings = rows.ledgerSettings()
        val syncSettings = rows.syncSettings()
        if (ledgerSettings == null && syncSettings == null) {
            if (rows.countLedgerRecords() > 0 || rows.countSyncRecords() > 0) throw LedgerStoreException("Ledger rows exist without their settings")
            return null
        }
        if (ledgerSettings == null || syncSettings == null) throw LedgerStoreException("A ledger settings row is missing")

        val base = json.decodeFromString(FinanceState.serializer(), open(ledgerSettings.ciphertext))
        val ledger = Reader(ledgerTable.all())
        val strippedGroups = ledger.read(Kinds.GROUP.name, Kinds.GROUP)
        val groupKeys = recordKeys(Kinds.GROUP.name, Kinds.GROUP, strippedGroups)
        val groups = strippedGroups.mapIndexed { index, group ->
            group.copy(
                expenses = ledger.read(childListKey(Kinds.GROUP_EXPENSE, groupKeys[index]), Kinds.GROUP_EXPENSE),
                settlements = ledger.read(childListKey(Kinds.SETTLEMENT, groupKeys[index]), Kinds.SETTLEMENT)
            )
        }
        val finance = base.copy(
            financialAccounts = ledger.read(Kinds.ACCOUNT),
            transactions = ledger.read(Kinds.TRANSACTION),
            categories = ledger.read(Kinds.CATEGORY),
            budgets = ledger.read(Kinds.BUDGET),
            groups = groups,
            expenseSets = ledger.read(Kinds.EXPENSE_SET),
            transfers = ledger.read(Kinds.TRANSFER),
            loans = ledger.read(Kinds.LOAN),
            loanPayments = ledger.read(Kinds.LOAN_PAYMENT),
            scheduledPayments = ledger.read(Kinds.SCHEDULED_PAYMENT),
            investments = ledger.read(Kinds.INVESTMENT),
            investmentAccounts = ledger.read(Kinds.INVESTMENT_ACCOUNT),
            investmentEntries = ledger.read(Kinds.INVESTMENT_ENTRY),
            investmentValuations = ledger.read(Kinds.INVESTMENT_VALUATION),
            exchangeRates = ledger.read(Kinds.EXCHANGE_RATE),
            balanceChecks = ledger.read(Kinds.BALANCE_CHECK),
            monthLocks = ledger.read(Kinds.MONTH_LOCK)
        )
        ledger.requireAllRead()

        val syncBase = json.decodeFromString(LocalSyncState.serializer(), open(syncSettings.ciphertext))
        val sync = Reader(syncTable.all())
        val syncState = syncBase.copy(
            pending = sync.read(Kinds.PENDING),
            held = sync.read(Kinds.HELD),
            entityVersions = LinkedHashMap<String, Long>().apply { sync.read(Kinds.VERSION).forEach { put(it.key, it.version) } }
        )
        sync.requireAllRead()
        return StoredLedger(finance, syncState)
    }

    /** Decodes the rows of one table, list by list; each row must be used exactly once. */
    private inner class Reader(all: List<Row>) {
        private val byList: Map<String, List<Row>> = all.groupBy { it.listKey }
        private val used = HashSet<String>()

        fun <T : Any> read(kind: Kind<T>): List<T> = read(kind.name, kind)

        fun <T : Any> read(listKey: String, kind: Kind<T>): List<T> {
            val stored = byList[listKey] ?: return emptyList()
            used += listKey
            val items = stored.map { json.decodeFromString(kind.serializer, open(it.ciphertext)) }
            val keys = recordKeys(listKey, kind, items)
            if (keys != stored.map { it.recordKey }) throw LedgerStoreException("A stored record does not match its key")
            return items.mapIndexed { index, item -> restoreAttachments(kind, keys[index], item) }
        }

        fun requireAllRead() {
            if (!used.containsAll(byList.keys)) throw LedgerStoreException("Stored records belong to no list")
        }
    }

    private fun <T : Any> restoreAttachments(kind: Kind<T>, recordKey: String, item: T): T {
        val named = attachmentNames(kind, recordKey, item)
        if (named.isEmpty()) return item
        return kind.withAttachments(item, named.map { (name, attachment) ->
            val content = files.read(name) ?: throw LedgerStoreException("An attachment file is missing")
            attachment.copy(base64Data = cipher.decrypt(content))
        })
    }

    private fun open(stored: String): String {
        if (!stored.startsWith(FILE_MARKER)) return cipher.decrypt(stored)
        val content = files.read(stored.removePrefix(FILE_MARKER)) ?: throw LedgerStoreException("A stored record file is missing")
        return cipher.decrypt(content)
    }

    // ------------------------------------------------------------------ writing

    private inner class Writer(private val fileJournal: FileJournal) {
        private var written = 0
        private var deleted = 0
        private var filesWritten = 0

        fun run(before: StoredLedger?, after: StoredLedger): SaveReport {
            if (before == null) writeEverything(after) else {
                if (before.finance != after.finance) {
                    diffLists(ledgerTable, financeLists(before.finance), financeLists(after.finance))
                    val plain = ledgerSettingsJson(after.finance)
                    if (ledgerSettingsJson(before.finance) != plain) writeLedgerSettings(plain)
                }
                if (before.sync != after.sync) {
                    diffLists(syncTable, syncLists(before.sync), syncLists(after.sync))
                    val plain = syncSettingsJson(after.sync)
                    if (syncSettingsJson(before.sync) != plain) writeSyncSettings(plain)
                }
            }
            return SaveReport(written, deleted, filesWritten)
        }

        private fun writeEverything(after: StoredLedger) {
            fileJournal.replacedEverything = true
            deleted += rows.clearLedgerRecords() + rows.clearLedgerSettings() + rows.clearSyncRecords() + rows.clearSyncSettings()
            financeLists(after.finance).forEach { writeList(ledgerTable, it) }
            syncLists(after.sync).forEach { writeList(syncTable, it) }
            writeLedgerSettings(ledgerSettingsJson(after.finance))
            writeSyncSettings(syncSettingsJson(after.sync))
        }

        private fun writeList(table: Table, list: RecordList) {
            val keys = list.keys
            val out = ArrayList<Row>(list.items.size)
            list.items.forEachIndexed { index, item ->
                attachmentNames(list.kind, keys[index], item).forEach { (name, attachment) -> writeFile(name, cipher.encrypt(attachment.base64Data)) }
                out += Row(keys[index], list.listKey, index * RecordOrder.GAP, seal(table.name, keys[index], plainJson(list.kind, item)))
            }
            table.upsert(out)
            written += out.size
        }

        private fun diffLists(table: Table, before: List<RecordList>, after: List<RecordList>) {
            val beforeByList = before.associateBy { it.listKey }
            val afterByList = after.associateBy { it.listKey }
            for (listKey in LinkedHashSet(beforeByList.keys + afterByList.keys)) {
                val old = beforeByList[listKey]
                val new = afterByList[listKey]
                if (old != null && new != null && old.items == new.items) continue
                diffList(table, listKey, old, new)
            }
        }

        private fun diffList(table: Table, listKey: String, before: RecordList?, after: RecordList?) {
            val kind = (after ?: before)!!.kind
            val stored = table.positions(listKey).associate { it.recordKey to it.position }
            val afterItems = after?.items.orEmpty()
            val afterKeys = after?.keys.orEmpty()
            val afterKeySet = afterKeys.toHashSet()
            val beforeByKey = before?.let { it.keys.zip(it.items).toMap() }.orEmpty()
            val positions = RecordOrder.assign(afterKeys.map { stored[it] })

            val changedRows = ArrayList<Row>()
            afterItems.forEachIndexed { index, item ->
                val key = afterKeys[index]
                val old = beforeByKey[key]
                var plain: String? = null
                val contentChanged = when {
                    old == item -> false
                    old == null -> true
                    else -> {
                        plain = plainJson(kind, item)
                        plainJson(kind, old) != plain
                    }
                }
                if (old != item) updateAttachments(kind, key, old, item)
                if (contentChanged || stored[key] != positions[index]) {
                    changedRows += Row(key, listKey, positions[index], seal(table.name, key, plain ?: plainJson(kind, item)))
                }
            }
            val removed = stored.keys.filter { it !in afterKeySet }
            beforeByKey.forEach { (key, item) ->
                if (key !in afterKeySet) attachmentNames(kind, key, item).forEach { fileJournal.deleteAfterCommit += it.first }
            }
            val replaced = changedRows.map { it.recordKey }.filter { it in stored } + removed
            replaced.chunked(IN_LIMIT).forEach { keys ->
                table.markers(keys).forEach { fileJournal.deleteAfterCommit += it.ciphertext.removePrefix(FILE_MARKER) }
            }
            if (changedRows.isNotEmpty()) table.upsert(changedRows)
            removed.chunked(IN_LIMIT).forEach { deleted += table.delete(it) }
            written += changedRows.size
        }

        private fun updateAttachments(kind: Kind<Any>, recordKey: String, old: Any?, item: Any) {
            val oldData = old?.let { attachmentNames(kind, recordKey, it) }.orEmpty().associate { (name, attachment) -> name to attachment.base64Data }
            val current = attachmentNames(kind, recordKey, item)
            current.forEach { (name, attachment) ->
                if (oldData[name] != attachment.base64Data) writeFile(name, cipher.encrypt(attachment.base64Data))
            }
            val kept = current.map { it.first }.toHashSet()
            oldData.keys.filter { it !in kept }.forEach { fileJournal.deleteAfterCommit += it }
        }

        private fun writeLedgerSettings(plain: String) {
            rows.ledgerSettings()?.ciphertext?.takeIf { it.startsWith(FILE_MARKER) }?.let { fileJournal.deleteAfterCommit += it.removePrefix(FILE_MARKER) }
            rows.upsertLedgerSettings(LedgerSettingsRow(ciphertext = seal("ledger_settings", "settings", plain)))
            written++
        }

        private fun writeSyncSettings(plain: String) {
            rows.syncSettings()?.ciphertext?.takeIf { it.startsWith(FILE_MARKER) }?.let { fileJournal.deleteAfterCommit += it.removePrefix(FILE_MARKER) }
            rows.upsertSyncSettings(SyncSettingsRow(ciphertext = seal("sync_settings", "settings", plain)))
            written++
        }

        /** Encrypts a row value; a value above 256 KB goes to its own file under a new name and the row keeps a marker. */
        private fun seal(table: String, recordKey: String, plain: String): String {
            if (utf8Length(plain) <= LARGE_VALUE_BYTES) return cipher.encrypt(plain)
            val version = ByteArray(8).also(random::nextBytes)
            val name = "v-" + digest("$table\u0000$recordKey", 32) + "-" + hex(version)
            writeFile(name, cipher.encrypt(plain))
            return FILE_MARKER + name
        }

        private fun writeFile(name: String, ciphertext: String) {
            if (name !in fileJournal.written) fileJournal.written[name] = files.read(name)
            files.write(name, ciphertext)
            fileJournal.deleteAfterCommit -= name
            filesWritten++
        }
    }

    /** After commit: delete files no row refers to any more. After a full replace, also every file not written in it. */
    private fun finishFiles(fileJournal: FileJournal) {
        val doomed = LinkedHashSet(fileJournal.deleteAfterCommit)
        if (fileJournal.replacedEverything) {
            runCatching { files.list() }.getOrDefault(emptySet()).filterTo(doomed) { it !in fileJournal.written }
        }
        doomed.forEach { name -> runCatching { files.delete(name) } } // A file left behind is harmless; a lost one is not.
    }

    /** After rollback: delete files this transaction created and restore the ones it overwrote. */
    private fun rollBackFiles(fileJournal: FileJournal) {
        fileJournal.written.entries.reversed().forEach { (name, previous) ->
            runCatching { if (previous == null) files.delete(name) else files.write(name, previous) }
        }
    }

    // ------------------------------------------------------------------ record lists

    private fun financeLists(finance: FinanceState): List<RecordList> {
        val groups = RecordList(Kinds.GROUP.name, Kinds.GROUP, finance.groups.map { it.copy(expenses = emptyList(), settlements = emptyList()) })
        val groupKeys = groups.keys
        return buildList {
            add(RecordList(Kinds.ACCOUNT.name, Kinds.ACCOUNT, finance.financialAccounts))
            add(RecordList(Kinds.TRANSACTION.name, Kinds.TRANSACTION, finance.transactions))
            add(RecordList(Kinds.CATEGORY.name, Kinds.CATEGORY, finance.categories))
            add(RecordList(Kinds.BUDGET.name, Kinds.BUDGET, finance.budgets))
            add(groups)
            finance.groups.forEachIndexed { index, group ->
                add(RecordList(childListKey(Kinds.GROUP_EXPENSE, groupKeys[index]), Kinds.GROUP_EXPENSE, group.expenses))
                add(RecordList(childListKey(Kinds.SETTLEMENT, groupKeys[index]), Kinds.SETTLEMENT, group.settlements))
            }
            add(RecordList(Kinds.EXPENSE_SET.name, Kinds.EXPENSE_SET, finance.expenseSets))
            add(RecordList(Kinds.TRANSFER.name, Kinds.TRANSFER, finance.transfers))
            add(RecordList(Kinds.LOAN.name, Kinds.LOAN, finance.loans))
            add(RecordList(Kinds.LOAN_PAYMENT.name, Kinds.LOAN_PAYMENT, finance.loanPayments))
            add(RecordList(Kinds.SCHEDULED_PAYMENT.name, Kinds.SCHEDULED_PAYMENT, finance.scheduledPayments))
            add(RecordList(Kinds.INVESTMENT.name, Kinds.INVESTMENT, finance.investments))
            add(RecordList(Kinds.INVESTMENT_ACCOUNT.name, Kinds.INVESTMENT_ACCOUNT, finance.investmentAccounts))
            add(RecordList(Kinds.INVESTMENT_ENTRY.name, Kinds.INVESTMENT_ENTRY, finance.investmentEntries))
            add(RecordList(Kinds.INVESTMENT_VALUATION.name, Kinds.INVESTMENT_VALUATION, finance.investmentValuations))
            add(RecordList(Kinds.EXCHANGE_RATE.name, Kinds.EXCHANGE_RATE, finance.exchangeRates))
            add(RecordList(Kinds.BALANCE_CHECK.name, Kinds.BALANCE_CHECK, finance.balanceChecks))
            add(RecordList(Kinds.MONTH_LOCK.name, Kinds.MONTH_LOCK, finance.monthLocks))
        }
    }

    private fun syncLists(sync: LocalSyncState): List<RecordList> = listOf(
        RecordList(Kinds.PENDING.name, Kinds.PENDING, sync.pending),
        RecordList(Kinds.HELD.name, Kinds.HELD, sync.held),
        RecordList(Kinds.VERSION.name, Kinds.VERSION, sync.entityVersions.map { (key, version) -> VersionEntry(key, version) })
    )

    private fun ledgerSettingsJson(finance: FinanceState): String = json.encodeToString(
        FinanceState.serializer(),
        finance.copy(
            financialAccounts = emptyList(), transactions = emptyList(), categories = emptyList(), budgets = emptyList(),
            groups = emptyList(), expenseSets = emptyList(), transfers = emptyList(), loans = emptyList(),
            loanPayments = emptyList(), scheduledPayments = emptyList(), investments = emptyList(),
            investmentAccounts = emptyList(), investmentEntries = emptyList(), investmentValuations = emptyList(),
            exchangeRates = emptyList(),
            balanceChecks = emptyList(),
            monthLocks = emptyList()
        )
    )

    private fun syncSettingsJson(sync: LocalSyncState): String = json.encodeToString(
        LocalSyncState.serializer(),
        sync.copy(pending = emptyList(), held = emptyList(), entityVersions = emptyMap())
    )

    /** The record's JSON with attachment data taken out (it lives in files). */
    private fun <T : Any> plainJson(kind: Kind<T>, item: T): String {
        val attachments = kind.attachments(item)
        val stripped = if (attachments.isEmpty()) item else kind.withAttachments(item, attachments.map { it.copy(base64Data = "") })
        return json.encodeToString(kind.serializer, stripped)
    }

    private fun <T : Any> attachmentNames(kind: Kind<T>, recordKey: String, item: T): List<Pair<String, EntryAttachment>> {
        val attachments = kind.attachments(item)
        if (attachments.isEmpty()) return emptyList()
        val seen = HashMap<String, Int>()
        return attachments.map { attachment ->
            val occurrence = seen.getOrDefault(attachment.id, 0)
            seen[attachment.id] = occurrence + 1
            ("a-" + digest("$recordKey\u0000${attachment.id}\u0000$occurrence", 40)) to attachment
        }
    }

    private inner class RecordList(val listKey: String, kind: Kind<*>, val items: List<Any>) {
        @Suppress("UNCHECKED_CAST")
        val kind: Kind<Any> = kind as Kind<Any>
        val keys: List<String> by lazy { recordKeys(listKey, this.kind, items) }
    }

    private class Table(
        val name: String,
        val positions: (String) -> List<RecordPosition>,
        val markers: (List<String>) -> List<RecordCiphertext>,
        val upsert: (List<Row>) -> Unit,
        val delete: (List<String>) -> Int,
        val all: () -> List<Row>
    )

    private class Row(val recordKey: String, val listKey: String, val position: Long, val ciphertext: String)

    private class FileJournal {
        /** Every file written in the transaction, with its content from before (null when it did not exist). */
        val written = LinkedHashMap<String, String?>()
        val deleteAfterCommit = LinkedHashSet<String>()
        var replacedEverything = false
    }

    private class MoveRefused(message: String) : Exception(message)

    private companion object {
        const val UNREADABLE = "Local ledger rows are unreadable. They were not replaced or erased."
        const val FILE_MARKER = "lv1:"
        const val LARGE_VALUE_BYTES = 256 * 1024
        const val IN_LIMIT = 500
        val random = SecureRandom()
        private val digests = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

        fun <T : Any> recordKeys(listKey: String, kind: Kind<T>, items: List<T>): List<String> {
            val seen = HashMap<String, Int>()
            return items.map { item ->
                val id = kind.id(item)
                val occurrence = seen.getOrDefault(id, 0)
                seen[id] = occurrence + 1
                kind.name + ":" + digest("$listKey\u0000$id\u0000$occurrence", 32)
            }
        }

        /** Reveals no amount: the account ID and month only, hashed. */
        fun totalsKey(key: MonthKey): String = "t:" + digest("${key.accountId}\u0000${key.month}", 32)

        fun childListKey(kind: Kind<*>, groupKey: String): String = kind.name + "@" + groupKey.substringAfter(':')

        fun digest(value: String, length: Int): String =
            hex(digests.get()!!.digest(value.toByteArray(Charsets.UTF_8))).take(length)

        fun hex(bytes: ByteArray): String {
            val out = StringBuilder(bytes.size * 2)
            for (byte in bytes) {
                val value = byte.toInt() and 0xff
                out.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
            }
            return out.toString()
        }

        const val HEX = "0123456789abcdef"

        fun utf8Length(value: String): Int {
            if (value.length * 3 <= LARGE_VALUE_BYTES) return value.length * 3
            var bytes = 0
            for (char in value) bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                char.isSurrogate() -> 2
                else -> 3
            }
            return bytes
        }
    }

    /** One kind of record: its name (part of every key), its JSON shape, its ID, and where its attachments are. */
    private class Kind<T : Any>(
        val name: String,
        val serializer: KSerializer<T>,
        val id: (T) -> String,
        val attachments: (T) -> List<EntryAttachment> = { emptyList() },
        val withAttachments: (T, List<EntryAttachment>) -> T = { item, _ -> item }
    )

    @Serializable
    private data class VersionEntry(val key: String, val version: Long)

    private object Kinds {
        val ACCOUNT = Kind("financial_account", FinancialAccount.serializer(), { it.id })
        val TRANSACTION = Kind("transaction", Transaction.serializer(), { it.id }, { it.attachments }, { item, list -> item.copy(attachments = list) })
        val CATEGORY = Kind("category", LedgerCategory.serializer(), { it.id })
        val BUDGET = Kind("budget", Budget.serializer(), { FinanceRepository.stableId("budget:${it.category}") })
        val GROUP = Kind("group", FriendGroup.serializer(), { it.id })
        val GROUP_EXPENSE = Kind("group_expense", SharedExpense.serializer(), { it.id }, { it.attachments }, { item, list -> item.copy(attachments = list) })
        val SETTLEMENT = Kind("settlement", Settlement.serializer(), { it.id })
        val EXPENSE_SET = Kind("expense_set", ExpenseSet.serializer(), { it.id })
        val TRANSFER = Kind("transfer", AccountTransfer.serializer(), { it.id })
        val LOAN = Kind("loan", Loan.serializer(), { it.id })
        val LOAN_PAYMENT = Kind("loan_payment", LoanPayment.serializer(), { it.id })
        val SCHEDULED_PAYMENT = Kind("scheduled_payment", ScheduledPayment.serializer(), { it.id })
        val INVESTMENT = Kind("investment", Investment.serializer(), { it.id })
        val INVESTMENT_ACCOUNT = Kind("investment_account", InvestmentAccount.serializer(), { it.id })
        val INVESTMENT_ENTRY = Kind("investment_entry", InvestmentEntry.serializer(), { it.id }, { it.attachments }, { item, list -> item.copy(attachments = list) })
        val INVESTMENT_VALUATION = Kind("investment_valuation", InvestmentValuation.serializer(), { it.id })
        val EXCHANGE_RATE = Kind("exchange_rate", ExchangeRate.serializer(), { it.id })
        val BALANCE_CHECK = Kind("balance_check", BalanceCheck.serializer(), { it.id })
        val MONTH_LOCK = Kind("month_lock", MonthLock.serializer(), { it.id })
        val PENDING = Kind("pending", PendingOperation.serializer(), { it.operationId })
        val HELD = Kind("held", HeldOperation.serializer(), { it.operation.operationId })
        val VERSION = Kind("entity_version", VersionEntry.serializer(), { it.key })
    }
}
