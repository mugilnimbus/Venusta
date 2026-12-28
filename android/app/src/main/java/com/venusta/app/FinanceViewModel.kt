package com.venusta.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.venusta.app.assistant.AssistantUiState
import com.venusta.app.assistant.FinanceAssistantController
import com.venusta.app.assistant.FinanceAssistantInferenceLocation
import com.venusta.app.assistant.FinanceAssistantSettings
import com.venusta.app.data.AccountDeletionResponse
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.InviteResponse
import com.venusta.app.data.PendingOperation
import com.venusta.app.data.ScannedPhotos
import com.venusta.app.data.SyncUiState
import com.venusta.app.data.UsernameAvailabilityResponse
import com.venusta.app.edits.LedgerEdits
import com.venusta.app.edits.LedgerWriter
import com.venusta.app.ledger.RecordChange
import com.venusta.app.sync.SyncManager
import com.venusta.app.ui.entry.EntryDraftStore
import com.venusta.app.ui.cleanupSensitiveCaches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FinanceViewModel(application: Application) : AndroidViewModel(application) {
    val entryDrafts = EntryDraftStore()
    private val repository = FinanceRepository.get(application)
    private val syncManager = SyncManager.get(application)
    val state: StateFlow<FinanceState> = repository.state
    val localDataError: StateFlow<String?> = repository.localDataError
    val syncState: StateFlow<SyncUiState> = syncManager.uiState
    /** The photos of scanned invoices, for the chat and the history. */
    val photos = ScannedPhotos(application)
    private val assistant: FinanceAssistantController = FinanceAssistantController(application, viewModelScope, repository, photos).also { controller ->
        controller.settingApplier = { key, value -> edits.cards.applySetting(key, value) }
    }
    val assistantState: StateFlow<AssistantUiState> = assistant.state

    /** Writes an edit, queues its sync, and moves the payment reminders when a due date may have changed. */
    private val ledger = object : LedgerWriter {
        override val state: FinanceState get() = repository.state.value

        override fun update(operations: List<PendingOperation>, transform: (FinanceState) -> FinanceState): Boolean {
            val before = state
            val written = repository.update(operations, transform)
            if (operations.isNotEmpty()) syncManager.schedule()
            val after = state
            if (before.loans != after.loans || before.loanPayments != after.loanPayments || before.scheduledPayments != after.scheduledPayments) PaymentReminderScheduler.schedule(application)
            return written
        }
    }

    /** Every change the screens make to the ledger. */
    val edits = LedgerEdits(ledger, syncManager::currentUser, { assistant.recordEdited(it) })

    fun sendAssistantMessage(text: String, screen: String) = assistant.send(text, screen, state.value)
    /** Saves the entry the assistant prepared, after the user's tap. */
    fun confirmAssistantAction(draftId: String) {
        val draft = assistant.state.value.entryDrafts.firstOrNull { it.id == draftId } ?: return
        viewModelScope.launch {
            // The ledger before this save, so the chat can keep exactly what changed for Undo.
            val before = state.value
            val outcome = edits.cards.save(draft)
            assistant.entrySaved(before, draft, outcome.saved, outcome.detail, outcome.record)
        }
    }

    fun undoAssistantChange(messageId: String) {
        val undo = assistant.undoFor(messageId)?.takeIf { !it.undone } ?: return
        val refusal = edits.cards.undo(undo)
        if (refusal == null) assistant.markUndone(messageId) else assistant.undoFailed(refusal)
    }

    /** The assistant reads an invoice photo and prepares an entry card. */
    fun scanAssistantPhoto(uri: android.net.Uri) = assistant.scanPhoto(uri, state.value, state.value.invoiceScanMode)

    /** The user corrected the entry on the full review screen and saved it there. [before] is the ledger before that, for Undo. */
    fun assistantDraftReviewed(draftId: String, before: FinanceState? = null) {
        val draft = assistant.state.value.entryDrafts.firstOrNull { it.id == draftId } ?: return
        assistant.entrySaved(before, draft, true, "", reviewed = true)
    }

    fun changeAssistantDraftCategory(draftId: String, proposal: String, chosen: String) = assistant.changeDraftCategory(draftId, proposal, chosen)

    fun changeAssistantDraftAccount(draftId: String, accountId: String) {
        val account = state.value.financialAccounts.firstOrNull { it.id == accountId && it.active } ?: return
        assistant.changeDraftAccount(draftId, account.id, account.name)
    }
    fun cancelAssistantAction(draftId: String? = null) = assistant.cancelPending(draftId)
    fun clearAssistantConversation() = assistant.clearConversation()
    fun refreshAssistantRuntime() = assistant.refreshRuntimeStatus()
    fun testAssistantServer() = assistant.testRemoteInference()
    fun resetAssistantTelemetry() = assistant.resetLifetimeTelemetry()
    fun openAssistantRuntime(): Boolean = assistant.openRuntimeApp()
    fun updateAssistantSettings(value: FinanceAssistantSettings) = assistant.updateSettings(value)

    fun switchAssistantLocation(location: FinanceAssistantInferenceLocation) = assistant.switchLocation(location)
    fun restoreAssistantSettings() = assistant.restoreSettings()

    /** Why the last change was refused (a locked month); the app shows it once. */
    val refusedChange: StateFlow<String?> = repository.refusedChange
    fun clearRefusedChange() = repository.clearRefusedChange()

    /** Earlier versions of one record, newest first, with the time each was replaced. */
    suspend fun recordHistory(type: String, id: String, scopeId: String = "SELF"): List<Pair<Long, RecordChange>> =
        withContext(Dispatchers.IO) {
            runCatching { repository.recordHistory(type, scopeId, id) }
                .onFailure { android.util.Log.w("Venusta", "Earlier versions could not be read", it) }
                .getOrDefault(emptyList())
        }

    fun exportJson(): String = repository.exportJson()
    fun importJson(raw: String): Result<Unit> = repository.replaceFromJson(raw).onSuccess {
        entryDrafts.clearAll(); repository.queueInitialUploadIfNeeded(); syncManager.schedule()
    }
    /** They hold amounts and names from the ledger, so they go with it. */
    private suspend fun clearChatAndPhotos() {
        assistant.clearConversation().join()
        photos.clear()
    }

    fun reset(done: () -> Unit = {}) {
        entryDrafts.clearAll()
        viewModelScope.launch {
            clearChatAndPhotos()
            syncManager.erase()
            // Photos and reports that wait in the cache would otherwise stay for a few minutes.
            withContext(Dispatchers.IO) { cleanupSensitiveCaches(getApplication(), nowMillis = Long.MAX_VALUE) }
            done()
        }
    }

    fun serverUrl(): String = syncManager.serverUrl()
    fun register(serverUrl: String, invite: String, username: String, displayName: String, password: String, done: (Result<Unit>) -> Unit) {
        viewModelScope.launch { done(syncManager.register(serverUrl, invite, username, displayName, password).onSuccess { entryDrafts.clearAll() }) }
    }
    fun login(serverUrl: String, username: String, password: String, done: (Result<Unit>) -> Unit) {
        viewModelScope.launch { done(syncManager.login(serverUrl, username, password).onSuccess { entryDrafts.clearAll() }) }
    }
    fun checkUsername(serverUrl: String, username: String, done: (Result<UsernameAvailabilityResponse>) -> Unit) {
        viewModelScope.launch { done(syncManager.usernameAvailability(serverUrl, username)) }
    }
    fun saveProfile(name: String, currency: String, done: (Result<Unit>) -> Unit = {}) {
        if (!edits.preferences.updateCurrency(currency)) {
            done(Result.failure(IllegalArgumentException("Enter a valid ISO currency code, such as EUR, USD or INR")))
            return
        }
        if (syncManager.currentUser() == null) {
            edits.preferences.updateOwnerName(name)
            done(Result.success(Unit))
        } else viewModelScope.launch { done(syncManager.updateDisplayName(name)) }
    }
    fun logout() { entryDrafts.clearAll(); viewModelScope.launch { syncManager.logout() } }
    fun syncNow(done: (Result<Unit>) -> Unit = {}) { viewModelScope.launch { done(syncManager.syncNow()) } }
    /** Runs in the view model's scope, so leaving the screen never cuts a sync short. */
    fun refreshFromServer() { viewModelScope.launch { syncManager.refreshIfIdle() } }
    fun joinGroup(code: String, done: (Result<String>) -> Unit) { viewModelScope.launch { done(syncManager.joinGroup(code)) } }
    fun groupServers() = syncManager.groupServers()
    fun joinGroupOnServer(serverUrl: String, code: String, username: String, password: String, done: (Result<Unit>) -> Unit) {
        viewModelScope.launch { done(syncManager.joinGroupOnServer(serverUrl, code, username, password)) }
    }
    fun leaveGroupServer(serverUrl: String, done: (Result<Unit>) -> Unit) { viewModelScope.launch { done(syncManager.leaveGroupServer(serverUrl)) } }
    fun createGroupInvite(groupId: String, done: (Result<String>) -> Unit) { viewModelScope.launch { done(syncManager.createGroupInvite(groupId)) } }
    fun createAccountInvite(done: (Result<InviteResponse>) -> Unit) { viewModelScope.launch { done(syncManager.createAccountInvite()) } }
    fun deleteCloudAccount(username: String, password: String, permanent: Boolean, done: (Result<AccountDeletionResponse>) -> Unit) {
        viewModelScope.launch { done(syncManager.deleteAccount(username, password, permanent).onSuccess { entryDrafts.clearAll(); clearChatAndPhotos() }) }
    }

    override fun onCleared() {
        entryDrafts.clearAll()
        assistant.shutdown()
        super.onCleared()
    }
}
