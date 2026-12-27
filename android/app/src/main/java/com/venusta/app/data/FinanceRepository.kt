package com.venusta.app.data

import android.annotation.SuppressLint
import android.content.Context
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ledger.RecordChange
import com.venusta.app.ledger.lockedMonthChange
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class FinanceRepository internal constructor(context: Context, private val database: FinanceDatabase = FinanceDatabase.get(context), private val localCipher: RecordCipher = LocalCipher()) {
    private val legacyPreferences = context.getSharedPreferences("venusta", Context.MODE_PRIVATE)
    /** Ledger rows use a data key wrapped by the Keystore key: one Keystore call per run instead of one per row. */
    private val rowCipher = DataKeyCipher(localCipher, PreferencesKeySlot(context))
    private val ledgerStore = LedgerStore(
        database,
        rowCipher,
        FolderAttachmentFiles(File(context.filesDir, "ledger-attachments"))
    )
    private val startup = openLedger()
    /** ROWS: one row per record. SNAPSHOT: the old single block, kept for this run when the one-time move did not happen. */
    private val storage = startup.storage
    /** What the rows hold now: the `before` of the next save. Changes only after a commit. */
    @Volatile private var lastSaved: StoredLedger? = startup.saved
    private val _localDataError = MutableStateFlow(startup.error)
    val localDataError: StateFlow<String?> = _localDataError.asStateFlow()
    private val _state = MutableStateFlow(startup.finance ?: FinanceState())
    val state: StateFlow<FinanceState> = _state.asStateFlow()
    private val _syncState = MutableStateFlow(startup.sync ?: LocalSyncState())
    val syncState: StateFlow<LocalSyncState> = _syncState.asStateFlow()

    /** What the local change being saved replaced; written to the edit history with it. */
    private var pendingHistory: List<RecordChange> = emptyList()

    /** Earlier versions of one record, newest first (M-08). */
    fun recordHistory(type: String, scopeId: String, id: String): List<Pair<Long, RecordChange>> = ledgerStore.history(type, scopeId, id)

    private val _refusedChange = MutableStateFlow<String?>(null)
    /** Why the last local change was refused, for a message on screen; null after [clearRefusedChange]. */
    val refusedChange: StateFlow<String?> = _refusedChange.asStateFlow()
    fun clearRefusedChange() { _refusedChange.value = null }

    /**
     * Applies one local change. Returns false, and changes nothing, while local data is locked for recovery;
     * the app then shows the recovery screen instead of crashing in a save.
     */
    @Synchronized
    fun update(operations: List<PendingOperation> = emptyList(), transform: (FinanceState) -> FinanceState): Boolean {
        if (_localDataError.value != null) return false
        val next = normalizeFinanceState(transform(_state.value))
        val changes = LedgerRecords.diff(_state.value, next)
        // M-14: a change dated in a locked month is refused whole, so nothing is queued for sync either.
        lockedMonthChange(_state.value, changes)?.let {
            _refusedChange.value = "That month is locked. Unlock it to change its entries."
            return false
        }
        pendingHistory = changes
        val nextSync = queueOperations(_syncState.value, operations)
        persist(next, nextSync)
        _state.value = next
        _syncState.value = nextSync
        return true
    }

    fun exportJson(): String = json.encodeToString(_state.value)

    @Synchronized
    fun replaceFromJson(raw: String): Result<Unit> = runCatching {
        val next = normalizeFinanceState(json.decodeFromString<FinanceState>(raw))
        require(next.schemaVersion in 1..3) { "Unsupported backup version" }
        val nextSync = _syncState.value.copy(initialUploadQueued = false)
        if (_localDataError.value != null) rowCipher.replaceUnreadableKey()
        persist(next, nextSync)
        _state.value = next
        _syncState.value = nextSync
        _localDataError.value = null
    }

    fun reset() {
        val emptyState = FinanceState()
        val emptySync = LocalSyncState()
        if (_localDataError.value != null) rowCipher.replaceUnreadableKey()
        // Erasing the ledger erases the earlier versions too, in the same transaction.
        persist(emptyState, emptySync) { ledgerStore.clearHistory() }
        _state.value = emptyState
        _syncState.value = emptySync
        _localDataError.value = null
    }

    @Synchronized
    fun adoptAuthenticatedUser(user: UserResponse) {
        ensureWritable()
        val cleanName = user.displayName.trim()
        if (cleanName.isBlank()) return
        val oldName = _state.value.ownerName
        val account = GroupMemberAccount(user.id, user.username, cleanName)
        val nextGroups = _state.value.groups.map { group ->
            group.copy(
                members = (group.members.map { if (it == oldName) cleanName else it } + cleanName).distinct(),
                memberAccounts = (group.memberAccounts.filterNot { it.userId == user.id } + account).distinctBy { it.userId },
                expenses = group.expenses.map { expense ->
                    expense.copy(
                        paidBy = if (expense.paidBy == oldName) cleanName else expense.paidBy,
                        participants = expense.participants.map { if (it == oldName) cleanName else it }
                    )
                },
                settlements = group.settlements.map { settlement ->
                    settlement.copy(
                        from = if (settlement.from == oldName) cleanName else settlement.from,
                        to = if (settlement.to == oldName) cleanName else settlement.to
                    )
                }
            )
        }
        val changedGroups = _state.value.groups.zip(nextGroups)
            .filter { (before, after) -> before != after }
            .map { it.second }
        if (oldName == cleanName && changedGroups.isEmpty()) return
        val nextState = _state.value.copy(ownerName = cleanName, groups = nextGroups)
        val operations = buildList {
            if (oldName != cleanName) {
                add(upsert("PROFILE", stableId("profile"), "PERSONAL", "SELF", json.encodeToString(ProfilePayload(cleanName, nextState.currencyCode, nextState.monthStartDay))))
            }
            changedGroups.forEach { group ->
                add(upsert("GROUP", group.id, "GROUP", group.id, json.encodeToString(group.copy(expenses = emptyList(), settlements = emptyList()))))
                group.expenses.forEach { add(upsert("GROUP_EXPENSE", it.id, "GROUP", group.id, json.encodeToString(it))) }
                group.settlements.forEach { add(upsert("SETTLEMENT", it.id, "GROUP", group.id, json.encodeToString(it))) }
            }
        }
        val nextSync = queueOperations(_syncState.value, operations)
        persist(nextState, nextSync)
        _state.value = nextState
        _syncState.value = nextSync
    }

    @Synchronized
    fun forgetDeletedGroups() {
        val next = withoutDeletedGroups(_syncState.value)
        if (next != _syncState.value) saveSync(next)
    }

    @Synchronized
    fun queueInitialUploadIfNeeded() {
        ensureWritable()
        if (_syncState.value.initialUploadQueued) return
        val operations = allEntityOperations(_state.value)
        val next = queueOperations(_syncState.value, operations).copy(initialUploadQueued = true)
        saveSync(next)
    }

    @Synchronized
    fun completePush(results: List<SyncOperationResult>): PushOutcome {
        ensureWritable()
        val outcome = resolvePush(_syncState.value, results)
        saveSync(outcome.sync)
        return outcome
    }

    /** Sets the main server's pull cursor, for a push to a group server that must not move it. */
    @Synchronized
    fun restoreCursor(cursor: Long) {
        ensureWritable()
        saveSync(_syncState.value.copy(cursor = cursor))
    }

    /** Removes groups from this phone when the user leaves their group server. Not an edit, so no lock applies. */
    @Synchronized
    fun forgetGroups(groupIds: Set<String>) {
        ensureWritable()
        val next = _state.value.copy(groups = _state.value.groups.filterNot { it.id in groupIds })
        val nextSync = _syncState.value.copy(pending = _syncState.value.pending.filterNot { it.scopeType == "GROUP" && it.scopeId in groupIds })
        persist(next, nextSync)
        _state.value = next
        _syncState.value = nextSync
    }

    /** [advanceCursor] is false for changes from a group server, which keeps its own cursor (ADR 0011). */
    fun applyRemote(changes: List<SyncChange>, cursor: Long, advanceCursor: Boolean = true) =
        applyInOrder(changes.sortedBy { it.serverSeq }, cursor, advanceCursor)

    /** Applies the server's whole copy, with all its pages together, so no record arrives without the group it belongs to. */
    fun applySnapshot(records: List<SyncChange>, cursor: Long) = applyInOrder(snapshotOrder(records), cursor, advanceCursor = true)

    @Synchronized
    private fun applyInOrder(changes: List<SyncChange>, cursor: Long, advanceCursor: Boolean) {
        ensureWritable()
        var nextState = _state.value
        // A change still queued on this device wins until it is pushed; the push then rebases it on the server version.
        val queued = _syncState.value.pending.map { it.entityKey() }.toSet()
        changes.filterNot { it.entityKey() in queued }.forEach { change -> nextState = mergeRemote(nextState, change) }
        nextState = normalizeFinanceState(nextState)
        val versions = _syncState.value.entityVersions.toMutableMap()
        changes.forEach { versions[it.entityKey()] = it.serverVersion }
        val nextCursor = if (advanceCursor) maxOf(_syncState.value.cursor, cursor) else _syncState.value.cursor
        val nextSync = _syncState.value.copy(cursor = nextCursor, entityVersions = versions)
        persist(nextState, nextSync)
        _state.value = nextState
        _syncState.value = nextSync
    }

    private fun saveSync(next: LocalSyncState) {
        persist(_state.value, next)
        _syncState.value = next
    }

    private fun queueOperations(current: LocalSyncState, operations: List<PendingOperation>): LocalSyncState {
        val prepared = operations.map { operation ->
            val prior = current.pending.lastOrNull { it.entityKey() == operation.entityKey() }
            operation.copy(baseVersion = prior?.baseVersion ?: current.entityVersions[operation.entityKey()])
        }
        val replacedKeys = prepared.map { it.entityKey() }.toSet()
        return current.copy(
            pending = current.pending.filterNot { it.entityKey() in replacedKeys } + prepared,
            held = current.held.filterNot { it.operation.entityKey() in replacedKeys }
        )
    }

    private fun ensureWritable() {
        check(_localDataError.value == null) { "Local data is locked for recovery and was not overwritten" }
    }

    @Synchronized
    private fun persist(state: FinanceState, sync: LocalSyncState, afterWrite: () -> Unit = {}) {
        runBlocking {
            withContext(Dispatchers.IO) {
                ledgerStore.inTransaction { writeLedger(state, sync); afterWrite() }
            }
        }
        // Only after the transaction committed.
        if (storage == LedgerStorage.ROWS) lastSaved = StoredLedger(state, sync)
    }

    /** Writes the changed rows, or the old block for this run, inside the caller's LedgerStore transaction. */
    private fun writeLedger(state: FinanceState, sync: LocalSyncState) {
        when (storage) {
            LedgerStorage.ROWS -> ledgerStore.save(lastSaved, StoredLedger(state, sync))
            LedgerStorage.SNAPSHOT -> database.snapshots().save(encryptedSnapshot(state, sync))
        }
        // M-08: the earlier versions of what a local edit replaced, in the same transaction as the edit.
        pendingHistory.takeIf { it.isNotEmpty() }?.let { ledgerStore.saveHistory(it, System.currentTimeMillis()) }
        pendingHistory = emptyList()
    }

    /**
     * Loads the ledger rows. On the first start after the update there are none: the old block is read as before
     * and moved into rows once (LedgerStore.moveFromSnapshot). When the move is refused, this run keeps the block.
     */
    private fun openLedger(): Startup = runBlocking {
        withContext(Dispatchers.IO) {
            val stored = try {
                ledgerStore.load()
            } catch (error: LedgerStoreException) {
                return@withContext Startup(LedgerStorage.ROWS, saved = null, finance = null, sync = null, error = error.message)
            }
            if (stored != null) {
                val finance = runCatching { normalizeFinanceState(stored.finance) }
                return@withContext Startup(LedgerStorage.ROWS, stored, finance.getOrNull(), stored.sync, finance.exceptionOrNull()?.message)
            }
            val snapshot = loadOrMigrate()
            val rawFinance = runCatching { decodeFinanceJson(snapshotFinance(snapshot)) }
            val finance = rawFinance.mapCatching(::normalizeFinanceState)
            val sync = runCatching { decodeSync(snapshotSync(snapshot)) }
            val error = finance.exceptionOrNull()?.message ?: sync.exceptionOrNull()?.message
            if (finance.isFailure || sync.isFailure) {
                return@withContext Startup(LedgerStorage.SNAPSHOT, null, finance.getOrNull(), sync.getOrNull(), error)
            }
            val decoded = StoredLedger(rawFinance.getOrThrow(), sync.getOrThrow())
            when (ledgerStore.moveFromSnapshot(decoded)) {
                MoveResult.Moved -> Startup(LedgerStorage.ROWS, decoded, finance.getOrThrow(), decoded.sync, null)
                is MoveResult.Kept -> Startup(LedgerStorage.SNAPSHOT, null, finance.getOrThrow(), decoded.sync, null)
            }
        }
    }

    private fun encryptedSnapshot(state: FinanceState, sync: LocalSyncState) = AppSnapshot(
        financeStateJson = ENCRYPTED_MARKER,
        syncStateJson = ENCRYPTED_MARKER,
        financeStateCiphertext = localCipher.encrypt(json.encodeToString(state)),
        syncStateCiphertext = localCipher.encrypt(json.encodeToString(sync))
    )

    @SuppressLint("ApplySharedPref") // Synchronous removal is intentional after the durable encrypted copy.
    private fun loadOrMigrate(): AppSnapshot = runBlocking {
        withContext(Dispatchers.IO) {
            val snapshot = database.snapshots().load()?.let { existing ->
                if (existing.financeStateCiphertext != null && existing.syncStateCiphertext != null) existing
                else AppSnapshot(
                    financeStateJson = ENCRYPTED_MARKER,
                    syncStateJson = ENCRYPTED_MARKER,
                    financeStateCiphertext = localCipher.encrypt(existing.financeStateJson),
                    syncStateCiphertext = localCipher.encrypt(existing.syncStateJson)
                ).also(database.snapshots()::save)
            } ?: run {
                val state = legacyPreferences.getString(KEY_STATE, null)?.let(::decodeFinance) ?: FinanceState()
                val sync = legacyPreferences.getString(KEY_SYNC, null)?.let(::decodeSync) ?: LocalSyncState()
                AppSnapshot(
                    financeStateJson = ENCRYPTED_MARKER,
                    syncStateJson = ENCRYPTED_MARKER,
                    financeStateCiphertext = localCipher.encrypt(json.encodeToString(state)),
                    syncStateCiphertext = localCipher.encrypt(json.encodeToString(sync))
                ).also {
                    database.snapshots().save(it)
                }
            }
            // Legacy SharedPreferences contained plaintext JSON. Remove it only after the encrypted Room copy is durable.
            legacyPreferences.edit().remove(KEY_STATE).remove(KEY_SYNC).commit()
            snapshot
        }
    }

    private fun snapshotFinance(snapshot: AppSnapshot): String = snapshot.financeStateCiphertext?.let(localCipher::decrypt)
        ?: snapshot.financeStateJson

    private fun snapshotSync(snapshot: AppSnapshot): String = snapshot.syncStateCiphertext?.let(localCipher::decrypt)
        ?: snapshot.syncStateJson

    private fun decodeFinance(raw: String): FinanceState = normalizeFinanceState(decodeFinanceJson(raw))

    private fun decodeFinanceJson(raw: String): FinanceState = runCatching { json.decodeFromString<FinanceState>(raw) }
        .getOrElse { throw IllegalStateException("Local finance data is unreadable. It was not replaced or erased.", it) }

    private fun decodeSync(raw: String): LocalSyncState = runCatching { json.decodeFromString<LocalSyncState>(raw) }
        .getOrElse { throw IllegalStateException("Local sync queue is unreadable. It was not replaced or erased.", it) }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        @Volatile private var instance: FinanceRepository? = null
        fun get(context: Context): FinanceRepository = instance ?: synchronized(this) {
            instance ?: FinanceRepository(context.applicationContext).also { instance = it }
        }
        const val KEY_STATE = "state_v1"
        const val KEY_SYNC = "sync_v1"
        private const val ENCRYPTED_MARKER = "encrypted:v2"
        fun stableId(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString()
        fun upsert(type: String, id: String, scopeType: String, scopeId: String, payloadJson: String) = PendingOperation(
            UUID.randomUUID().toString(), type, id, "UPSERT", scopeType, scopeId, payloadJson
        )
        /** Every record of the ledger as the changes of a first upload. */
        internal fun allEntityOperations(state: FinanceState): List<PendingOperation> = buildList {
            add(upsert("PROFILE", stableId("profile"), "PERSONAL", "SELF", json.encodeToString(ProfilePayload(state.ownerName, state.currencyCode, state.monthStartDay))))
            state.financialAccounts.forEach { add(upsert("FINANCIAL_ACCOUNT", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.categories.forEach { add(upsert("CATEGORY", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.expenseSets.forEach { add(upsert("EXPENSE_SET", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.loans.forEach { add(upsert("LOAN", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.scheduledPayments.forEach { add(upsert("SCHEDULED_PAYMENT", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.investments.forEach { add(upsert("INVESTMENT", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.investmentAccounts.forEach { add(upsert("INVESTMENT_ACCOUNT", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.transfers.forEach { add(upsert("TRANSFER", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.transactions.forEach { add(upsert("TRANSACTION", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.loanPayments.forEach { add(upsert("LOAN_PAYMENT", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.investmentEntries.forEach { add(upsert("INVESTMENT_ENTRY", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.investmentValuations.forEach { add(upsert("INVESTMENT_VALUATION", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.exchangeRates.forEach { add(upsert("EXCHANGE_RATE", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.balanceChecks.forEach { add(upsert("BALANCE_CHECK", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.monthLocks.forEach { add(upsert("MONTH_LOCK", it.id, "PERSONAL", "SELF", json.encodeToString(it))) }
            state.budgets.forEach { add(upsert("BUDGET", stableId("budget:${it.category}"), "PERSONAL", "SELF", json.encodeToString(it))) }
            state.groups.forEach { group ->
                add(upsert("GROUP", group.id, "GROUP", group.id, json.encodeToString(group.copy(expenses = emptyList(), settlements = emptyList()))))
                group.expenses.forEach { add(upsert("GROUP_EXPENSE", it.id, "GROUP", group.id, json.encodeToString(it))) }
                group.settlements.forEach { add(upsert("SETTLEMENT", it.id, "GROUP", group.id, json.encodeToString(it))) }
            }
        }

        fun delete(type: String, id: String, scopeType: String, scopeId: String) = PendingOperation(
            UUID.randomUUID().toString(), type, id, "DELETE", scopeType, scopeId
        )
    }
}

private enum class LedgerStorage { ROWS, SNAPSHOT }

private class Startup(
    val storage: LedgerStorage,
    val saved: StoredLedger?,
    val finance: FinanceState?,
    val sync: LocalSyncState?,
    val error: String?
)

internal fun PendingOperation.entityKey(): String = "$scopeType:$scopeId:$entityType:$entityId"
private fun SyncChange.entityKey(): String = "$scopeType:$scopeId:$entityType:$entityId"
