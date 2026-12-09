package com.venusta.app.data

import com.venusta.app.LedgerRecords
import com.venusta.app.RecordChange
import com.venusta.app.lockedMonthChange

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.venusta.app.LedgerTotals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.time.LocalDate

internal fun balanceLoanPaymentComponents(payment: LoanPayment): LoanPayment {
    val principal = when {
        payment.principalMinor in 0..payment.amountMinor -> payment.principalMinor
        payment.interestMinor in 0..payment.amountMinor -> payment.amountMinor - payment.interestMinor
        else -> payment.amountMinor.coerceAtLeast(0L)
    }
    return payment.copy(
        principalMinor = principal,
        interestMinor = (payment.amountMinor - principal).coerceAtLeast(0L)
    )
}

class FinanceRepository private constructor(context: Context) {
    private val legacyPreferences = context.getSharedPreferences("venusta", Context.MODE_PRIVATE)
    private val database = FinanceDatabase.get(context)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val localCipher = LocalCipher()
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

    /** Monthly totals of _state.value; null until the background load finishes, and while local data is locked. */
    @Volatile private var totals: LedgerTotals? = null
    /** False after a save that could not update the saved totals; the background check then rewrites them. */
    @Volatile private var totalsRowsCurrent = true
    private val totalsWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ledger-totals").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val checkQueued = AtomicBoolean(false)

    /** What the local change being saved replaced; written to the edit history with it. */
    private var pendingHistory: List<RecordChange> = emptyList()

    /** Earlier versions of one record, newest first (M-08). */
    fun recordHistory(type: String, scopeId: String, id: String): List<Pair<Long, RecordChange>> = ledgerStore.history(type, scopeId, id)

    private val _refusedChange = MutableStateFlow<String?>(null)
    /** Why the last local change was refused, for a message on screen; null after [clearRefusedChange]. */
    val refusedChange: StateFlow<String?> = _refusedChange.asStateFlow()
    fun clearRefusedChange() { _refusedChange.value = null }

    /** Monthly totals that match the current state, or null while they are not ready. Read-only. */
    internal fun ledgerTotals(): LedgerTotals? = totals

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

    /**
     * Commits an assistant-originated command as one durable unit. The finance
     * snapshot, sync outbox, immutable receipt, balanced journal, and consumed
     * confirmation can never be partially applied.
     */
    @Synchronized
    fun executeAssistantCommand(
        spec: AssistantCommandSpec,
        operations: List<PendingOperation>,
        transform: (FinanceState) -> FinanceState
    ): AssistantCommandReceipt {
        ensureWritable()
        val assistant = database.assistant()
        fun existingReceipt(): AssistantCommandReceipt? = assistant.receipt(spec.commandId)?.let {
            AssistantCommandReceipt(
                commandId = it.commandId,
                resultJson = localCipher.decrypt(it.resultCiphertext),
                affectedEntityIds = it.affectedEntityIds.split(',').filter(String::isNotBlank),
                duplicate = true
            )
        }
        existingReceipt()?.let { return it }
        require(spec.commandId.isNotBlank() && spec.argumentsHash.isNotBlank()) { "Assistant command identity is required" }
        validateAssistantJournal(spec.postings)

        val next = normalizeFinanceState(transform(_state.value))
        require(lockedMonthChange(_state.value, LedgerRecords.diff(_state.value, next)) == null) { "That month is locked. Unlock it before changing its entries." }
        val nextSync = queueOperations(_syncState.value, operations)
        val now = System.currentTimeMillis()
        val journalId = UUID.randomUUID().toString()
        val receipt = AssistantActionReceiptEntity(
            commandId = spec.commandId,
            conversationId = spec.conversationId,
            toolName = spec.toolName,
            argumentsHash = spec.argumentsHash,
            previewCiphertext = localCipher.encrypt(spec.preview),
            state = "COMMITTED_LOCALLY",
            resultCiphertext = localCipher.encrypt(spec.resultJson),
            affectedEntityIds = spec.affectedEntityIds.joinToString(","),
            createdAtMillis = now,
            updatedAtMillis = now
        )
        var nextTotals: LedgerTotals? = null
        val completed = runBlocking {
            withContext(Dispatchers.IO) {
                ledgerStore.inTransaction<AssistantCommandReceipt> {
                    existingReceipt()?.let { return@inTransaction it }
                    nextTotals = writeLedger(next, nextSync)
                    if (spec.postings.isNotEmpty()) {
                        assistant.insertJournalEntry(
                            JournalEntryEntity(journalId, spec.commandId, localCipher.encrypt(spec.journalDescription), spec.journalEpochDay, now)
                        )
                        assistant.insertJournalPostings(spec.postings.map {
                            JournalPostingEntity(UUID.randomUUID().toString(), journalId, it.accountRef, it.direction, it.amountMinor)
                        })
                    }
                    assistant.insertReceipt(receipt)
                    assistant.updatePendingState(spec.pendingConfirmationId, "COMMITTED")
                    AssistantCommandReceipt(spec.commandId, spec.resultJson, spec.affectedEntityIds, duplicate = false)
                }
            }
        }
        if (!completed.duplicate) {
            rememberSaved(next, nextSync, nextTotals)
            _state.value = next
            _syncState.value = nextSync
            _localDataError.value = null
        }
        return completed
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
        scheduleTotalsCheck()
    }

    fun reset() {
        val emptyState = FinanceState()
        val emptySync = LocalSyncState()
        if (_localDataError.value != null) rowCipher.replaceUnreadableKey()
        persist(emptyState, emptySync)
        // Erasing the ledger erases the earlier versions too.
        ledgerStore.clearHistory()
        _state.value = emptyState
        _syncState.value = emptySync
        _localDataError.value = null
        scheduleTotalsCheck()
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
    @Synchronized
    fun applyRemote(changes: List<SyncChange>, cursor: Long, advanceCursor: Boolean = true) {
        ensureWritable()
        var nextState = _state.value
        // A change still queued on this device wins until it is pushed; the push then rebases it on the server version.
        val queued = _syncState.value.pending.map { it.entityKey() }.toSet()
        changes.sortedBy { it.serverSeq }.filterNot { it.entityKey() in queued }.forEach { change -> nextState = merge(nextState, change) }
        nextState = normalizeFinanceState(nextState)
        val versions = _syncState.value.entityVersions.toMutableMap()
        changes.forEach { versions[it.entityKey()] = it.serverVersion }
        val nextCursor = if (advanceCursor) maxOf(_syncState.value.cursor, cursor) else _syncState.value.cursor
        val nextSync = _syncState.value.copy(cursor = nextCursor, entityVersions = versions)
        persist(nextState, nextSync)
        _state.value = nextState
        _syncState.value = nextSync
    }

    private fun allEntityOperations(state: FinanceState): List<PendingOperation> = buildList {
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

    private fun merge(state: FinanceState, change: SyncChange): FinanceState {
        val delete = change.action == "DELETE"
        return when (change.entityType) {
                "PROFILE" -> if (delete) state else json.decodeFromJsonElement(ProfilePayload.serializer(), change.payload!!).let {
                    state.copy(ownerName = it.ownerName, currencyCode = it.currencyCode, monthStartDay = it.monthStartDay.coerceIn(1, 31))
                }
                "FINANCIAL_ACCOUNT" -> {
                    if (delete) state.copy(financialAccounts = state.financialAccounts.map {
                        if (it.id == change.entityId) it.copy(active = false) else it
                    }) else state.copy(financialAccounts = mergeItem(state.financialAccounts, change.entityId, false, change.payload) {
                        json.decodeFromJsonElement(FinancialAccount.serializer(), it)
                    })
                }
                "CATEGORY" -> state.copy(categories = mergeItem(state.categories, change.entityId, delete, change.payload) { json.decodeFromJsonElement(LedgerCategory.serializer(), it) })
                "TRANSACTION" -> state.copy(transactions = mergeItem(state.transactions, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Transaction.serializer(), it) })
                "EXPENSE_SET" -> state.copy(expenseSets = mergeItem(state.expenseSets, change.entityId, delete, change.payload) { json.decodeFromJsonElement(ExpenseSet.serializer(), it) })
                "TRANSFER" -> state.copy(transfers = mergeItem(state.transfers, change.entityId, delete, change.payload) { json.decodeFromJsonElement(AccountTransfer.serializer(), it) })
                "LOAN" -> state.copy(loans = mergeItem(state.loans, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Loan.serializer(), it) })
                "LOAN_PAYMENT" -> state.copy(loanPayments = mergeItem(state.loanPayments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(LoanPayment.serializer(), it) })
                "SCHEDULED_PAYMENT" -> state.copy(scheduledPayments = mergeItem(state.scheduledPayments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(ScheduledPayment.serializer(), it) })
                "INVESTMENT" -> state.copy(investments = mergeItem(state.investments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Investment.serializer(), it) })
                "INVESTMENT_ACCOUNT" -> state.copy(investmentAccounts = mergeItem(state.investmentAccounts, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentAccount.serializer(), it) })
                "INVESTMENT_ENTRY" -> state.copy(investmentEntries = mergeItem(state.investmentEntries, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentEntry.serializer(), it) })
                "INVESTMENT_VALUATION" -> state.copy(investmentValuations = mergeItem(state.investmentValuations, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentValuation.serializer(), it) })
                "EXCHANGE_RATE" -> state.copy(exchangeRates = mergeItem(state.exchangeRates, change.entityId, delete, change.payload) { json.decodeFromJsonElement(ExchangeRate.serializer(), it) })
                "BALANCE_CHECK" -> state.copy(balanceChecks = mergeItem(state.balanceChecks, change.entityId, delete, change.payload) { json.decodeFromJsonElement(BalanceCheck.serializer(), it) })
                "MONTH_LOCK" -> state.copy(monthLocks = mergeItem(state.monthLocks, change.entityId, delete, change.payload) { json.decodeFromJsonElement(MonthLock.serializer(), it) })
                "BUDGET" -> {
                    val incoming = if (delete) null else json.decodeFromJsonElement(Budget.serializer(), change.payload!!)
                    state.copy(budgets = state.budgets.filterNot { stableId("budget:${it.category}") == change.entityId } + listOfNotNull(incoming))
                }
                "GROUP" -> {
                    if (delete) state.copy(groups = state.groups.filterNot { it.id == change.entityId }) else {
                        val incoming = json.decodeFromJsonElement(FriendGroup.serializer(), change.payload!!)
                        val local = state.groups.firstOrNull { it.id == incoming.id }
                        val merged = incoming.copy(
                            members = (incoming.members + (local?.members ?: emptyList())).distinct(),
                            memberAccounts = (incoming.memberAccounts + (local?.memberAccounts ?: emptyList())).distinctBy { it.userId },
                            expenses = local?.expenses ?: incoming.expenses,
                            settlements = local?.settlements ?: incoming.settlements
                        )
                        state.copy(groups = state.groups.filterNot { it.id == incoming.id } + merged)
                    }
                }
                "GROUP_EXPENSE" -> state.copy(groups = state.groups.map { group ->
                    if (group.id != change.scopeId) group else group.copy(expenses = mergeItem(group.expenses, change.entityId, delete, change.payload) { json.decodeFromJsonElement(SharedExpense.serializer(), it) })
                })
                "SETTLEMENT" -> state.copy(groups = state.groups.map { group ->
                    if (group.id != change.scopeId) group else group.copy(settlements = mergeItem(group.settlements, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Settlement.serializer(), it) })
                })
                "GROUP_MEMBER" -> {
                    val member = json.decodeFromJsonElement(GroupMemberPayload.serializer(), change.payload!!)
                    if (delete) {
                        state.copy(groups = state.groups.map {
                            if (it.id == change.scopeId) it.copy(
                                members = it.members.filterNot { name -> name == member.displayName },
                                memberAccounts = it.memberAccounts.filterNot { account -> account.userId == member.userId }
                            ) else it
                        })
                    } else {
                        val account = GroupMemberAccount(member.userId, member.username, member.displayName)
                        state.copy(groups = state.groups.map {
                            if (it.id == change.scopeId) it.copy(
                                members = (it.members + member.displayName).distinct(),
                                memberAccounts = (it.memberAccounts.filterNot { existing -> existing.userId == member.userId } + account).distinctBy { existing -> existing.userId }
                            ) else it
                        })
                    }
                }
                else -> error("Unsupported synchronized entity type: ${change.entityType}")
            }
    }

    private inline fun <reified T : Any> mergeItem(items: List<T>, id: String, delete: Boolean, payload: JsonElement?, decode: (JsonElement) -> T): List<T> {
        val kept = items.filterNot { itemId(it) == id }
        return if (delete || payload == null) kept else listOf(decode(payload)) + kept
    }

    private fun itemId(item: Any): String = when (item) {
        is Transaction -> item.id
        is FinancialAccount -> item.id
        is LedgerCategory -> item.id
        is ExpenseSet -> item.id
        is AccountTransfer -> item.id
        is Loan -> item.id
        is LoanPayment -> item.id
        is ScheduledPayment -> item.id
        is Investment -> item.id
        is InvestmentAccount -> item.id
        is InvestmentEntry -> item.id
        is InvestmentValuation -> item.id
        is SharedExpense -> item.id
        is Settlement -> item.id
        is ExchangeRate -> item.id
        is BalanceCheck -> item.id
        is MonthLock -> item.id
        else -> error("no sync ID for ${item::class.simpleName}")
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
    private fun persist(state: FinanceState, sync: LocalSyncState) {
        val nextTotals = runBlocking {
            withContext(Dispatchers.IO) {
                ledgerStore.inTransaction { writeLedger(state, sync) }
            }
        }
        rememberSaved(state, sync, nextTotals)
    }

    /**
     * Writes the ledger inside the caller's LedgerStore transaction: changed rows and their monthly totals, or the
     * old block for this run. Returns the totals for [state], or null when there were none to update.
     * Call it before _state.value changes: the totals are updated from _state.value to [state].
     */
    private fun writeLedger(state: FinanceState, sync: LocalSyncState): LedgerTotals? {
        when (storage) {
            LedgerStorage.ROWS -> ledgerStore.save(lastSaved, StoredLedger(state, sync))
            LedgerStorage.SNAPSHOT -> database.snapshots().save(encryptedSnapshot(state, sync))
        }
        // M-08: the earlier versions of what a local edit replaced, in the same transaction as the edit.
        pendingHistory.takeIf { it.isNotEmpty() }?.let { ledgerStore.saveHistory(it, System.currentTimeMillis()) }
        pendingHistory = emptyList()
        // Totals are derived data: an overflow in them must never block saving the records. The check rebuilds them.
        val update = try {
            totals?.update(_state.value, state)
        } catch (_: ArithmeticException) {
            null
        } ?: return null
        if (storage == LedgerStorage.ROWS) ledgerStore.saveTotals(update.change)
        return update.totals
    }

    /** Call only after the transaction that wrote [state] and [sync] committed. */
    private fun rememberSaved(state: FinanceState, sync: LocalSyncState, nextTotals: LedgerTotals?) {
        if (storage == LedgerStorage.ROWS) lastSaved = StoredLedger(state, sync)
        totals = nextTotals
        if (nextTotals == null) {
            totalsRowsCurrent = false
            scheduleTotalsCheck()
        }
    }

    /** Queues one background check; a check already waiting covers later saves too. */
    private fun scheduleTotalsCheck() {
        if (checkQueued.compareAndSet(false, true)) totalsWorker.execute {
            checkQueued.set(false)
            checkTotals()
        }
    }

    /** Uses the saved totals at once, when they belong to the state loaded at start. [checkTotals] then verifies them. */
    private fun loadTotals() {
        if (storage != LedgerStorage.ROWS || _localDataError.value != null) return
        val loaded = _state.value
        val saved = runCatching { ledgerStore.loadTotals() }.getOrNull() ?: return
        val restored = runCatching { LedgerTotals.restore(loaded, saved) }.getOrNull() ?: return
        synchronized(this) {
            if (_state.value === loaded && totalsRowsCurrent && totals == null) totals = restored
        }
    }

    /**
     * Rebuilds the totals from every record, off the main thread, and replaces the saved totals when they differ
     * (ADR 0010: at start, a full rebuild checks the totals). Retries when a save changed the state meanwhile.
     */
    private fun checkTotals() {
        repeat(TOTALS_CHECK_ATTEMPTS) {
            if (_localDataError.value != null) return
            val state = _state.value
            val rebuilt = try {
                LedgerTotals.rebuild(state)
            } catch (error: Exception) {
                Log.w(TAG, "Monthly totals could not be built: ${error.javaClass.simpleName}")
                return
            }
            synchronized(this) {
                if (_state.value !== state || _localDataError.value != null) return@synchronized
                val current = totals
                if (current == null || !current.sameTotals(rebuilt) || !totalsRowsCurrent) {
                    if (current != null && !current.sameTotals(rebuilt)) Log.w(TAG, "Monthly totals differed from the records and were rebuilt")
                    if (storage == LedgerStorage.ROWS) {
                        try {
                            runBlocking(Dispatchers.IO) { ledgerStore.replaceTotals(rebuilt.months()) }
                            totalsRowsCurrent = true
                        } catch (error: Exception) {
                            Log.w(TAG, "Monthly totals were not saved: ${error.javaClass.simpleName}")
                        }
                    } else {
                        totalsRowsCurrent = true
                    }
                }
                totals = rebuilt
                return
            }
        }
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

    /**
     * Upgrades legacy name-based account references to stable IDs. Unknown legacy
     * names are preserved as user accounts instead of losing their ledger history.
     */
    private fun normalizeFinanceState(source: FinanceState): FinanceState {
        require(source.schemaVersion in 1..3) { "Unsupported finance schema version ${source.schemaVersion}" }
        val accounts = linkedMapOf<String, FinancialAccount>()
        source.financialAccounts.forEach { accounts[it.id] = it }
        if (accounts.isEmpty()) FinanceState.defaultFinancialAccounts.forEach { accounts[it.id] = it }

        val byName = accounts.values.associateBy { it.name.trim().lowercase() }.toMutableMap()
        fun inferType(name: String): FinancialAccountType = when {
            name.contains("cash", true) -> FinancialAccountType.CASH
            name.contains("saving", true) -> FinancialAccountType.SAVINGS
            name.contains("credit", true) || name.contains("card", true) -> FinancialAccountType.CREDIT_CARD
            name.contains("wallet", true) -> FinancialAccountType.DIGITAL_WALLET
            name.contains("bank", true) || name.contains("current", true) || name.contains("checking", true) -> FinancialAccountType.BANK
            else -> FinancialAccountType.OTHER
        }
        fun resolve(reference: String): String {
            val clean = reference.trim()
            if (clean.isBlank()) return DEFAULT_BANK_ACCOUNT_ID
            if (accounts.containsKey(clean)) return clean
            byName[clean.lowercase()]?.let { return it.id }
            val incomingId = runCatching { UUID.fromString(clean).toString() }.getOrNull()
            val id = incomingId ?: stableId("financial-account:$clean")
            val defaultName = FinanceState.defaultFinancialAccounts.firstOrNull { it.id == id }?.name
            val created = FinancialAccount(id, defaultName ?: if (incomingId != null) "Synced account" else clean.take(80), inferType(defaultName ?: clean))
            accounts[id] = created
            byName[clean.lowercase()] = created
            return id
        }
        fun resolveShared(reference: String): String {
            val clean = reference.trim()
            if (clean.isBlank()) return DEFAULT_BANK_ACCOUNT_ID
            if (accounts.containsKey(clean)) return clean
            return byName[clean.lowercase()]?.id ?: clean
        }
        fun completedOccurrences(payment: ScheduledPayment): List<Long> {
            if (payment.completedDueEpochDays.isNotEmpty() || payment.lastCompletedDueEpochDay == null) {
                return payment.completedDueEpochDays.distinct().sorted()
            }
            val start = LocalDate.ofEpochDay(payment.startEpochDay)
            val cutoff = payment.lastCompletedDueEpochDay
            return buildList {
                for (occurrence in 0 until 20_000) {
                    val multiplier = payment.intervalCount.toLong() * occurrence
                    val due = when (payment.intervalUnit) {
                        ScheduleIntervalUnit.DAYS -> start.plusDays(multiplier)
                        ScheduleIntervalUnit.WEEKS -> start.plusWeeks(multiplier)
                        ScheduleIntervalUnit.MONTHS -> start.plusMonths(multiplier)
                        ScheduleIntervalUnit.YEARS -> start.plusYears(multiplier)
                    }.toEpochDay()
                    if (due > cutoff) break
                    add(due)
                }
            }
        }

        return source.copy(
            schemaVersion = 3,
            categories = (source.categories + FinanceState.defaultCategories).distinctBy { "${it.type}:${it.name.trim().lowercase()}" },
            transactions = source.transactions.map { transaction ->
                val cleanLines = transaction.lineItems.mapNotNull { line ->
                    val description = line.description.trim().take(160)
                    val category = line.category.trim().take(80)
                    if (description.isBlank() || category.isBlank() || line.amountMinor <= 0) null
                    else line.copy(description = description, category = category)
                }.take(200)
                transaction.copy(
                    account = resolve(transaction.account),
                    lineItems = cleanLines.takeIf { it.size == transaction.lineItems.size && it.sumOf { line -> line.amountMinor } == transaction.amountMinor }.orEmpty(),
                    minuteOfDay = transaction.minuteOfDay?.takeIf { it in 0..1439 },
                    paymentMethod = transaction.paymentMethod.trim().take(80)
                )
            },
            transfers = source.transfers.map { it.copy(fromAccount = resolve(it.fromAccount), toAccount = resolve(it.toAccount)) },
            // A friend's group entry may carry their owner-scoped account UUID.
            // Keep unknown shared references out of this user's private account catalogue.
            groups = source.groups.map { group -> group.copy(expenses = group.expenses.map { it.copy(account = resolveShared(it.account)) }) },
            loans = source.loans.map { it.copy(account = resolve(it.account)) },
            loanPayments = source.loanPayments.map { payment ->
                // The payment total is canonical. Earlier builds could persist a
                // one-cent component mismatch after independently rounding principal
                // and interest. Preserve a valid principal and derive the exact
                // interest remainder so every downstream calculation balances.
                balanceLoanPaymentComponents(payment).copy(account = resolve(payment.account))
            },
            scheduledPayments = source.scheduledPayments.map { payment ->
                val completed = completedOccurrences(payment)
                payment.copy(account = resolve(payment.account), completedDueEpochDays = completed, lastCompletedDueEpochDay = completed.maxOrNull())
            },
            investmentEntries = source.investmentEntries.map { entry ->
                entry.copy(personalAccountId = entry.personalAccountId?.let(::resolve))
            },
            financialAccounts = accounts.values.toList()
        )
    }
    private fun decodeSync(raw: String): LocalSyncState = runCatching { json.decodeFromString<LocalSyncState>(raw) }
        .getOrElse { throw IllegalStateException("Local sync queue is unreadable. It was not replaced or erased.", it) }

    // Last in the class body, so the worker never sees a field that is not set yet.
    init {
        totalsWorker.execute(::loadTotals)
        scheduleTotalsCheck()
    }

    companion object {
        private const val TAG = "FinanceRepository"
        private const val TOTALS_CHECK_ATTEMPTS = 3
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

@kotlinx.serialization.Serializable data class ProfilePayload(val ownerName: String, val currencyCode: String, val monthStartDay: Int = 1)
@kotlinx.serialization.Serializable data class GroupMemberPayload(val userId: String, val username: String = "", val displayName: String)
