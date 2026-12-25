package com.venusta.app

import android.content.Context
import android.net.Uri
import com.venusta.app.data.TransactionType
import com.venusta.app.data.incomeCategories
import com.venusta.app.domain.CurrencyUnit
import com.venusta.app.domain.Money
import com.venusta.app.data.AssistantLocalStore
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.StoredPendingConfirmation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

enum class AssistantMessageRole { USER, ASSISTANT, STATUS }

data class AssistantUiMessage(
    val id: String,
    val role: AssistantMessageRole,
    val text: String,
    /** The model's answer quotes only numbers that came from the ledger tools. App-written messages leave it false. */
    val authoritative: Boolean = false,
    /** The record this message saved; the chat shows it as a card that opens the record for editing. */
    val saved: SavedRecordRef? = null,
    /** What Undo puts back for the change this message reports, until the chat is cleared. */
    val undo: AssistantUndo? = null
)

enum class SavedRecordKind { TRANSACTION, LOAN, TRANSFER, LOAN_PAYMENT, INVESTMENT_ENTRY }

data class SavedRecordRef(val kind: SavedRecordKind, val id: String) {
    /** Stored form, "KIND:id". */
    fun encode(): String = "${kind.name}:$id"

    companion object {
        fun decode(value: String?): SavedRecordRef? {
            val kind = value?.substringBefore(':', "")?.let { name -> SavedRecordKind.entries.firstOrNull { it.name == name } } ?: return null
            return value.substringAfter(':').takeIf { it.isNotBlank() }?.let { SavedRecordRef(kind, it) }
        }
    }
}

data class AssistantUiState(
    val conversationId: String = "",
    val messages: List<AssistantUiMessage> = emptyList(),
    val partial: String = "",
    val busy: Boolean = false,
    val runtimeInstalled: Boolean = false,
    val remoteConfigured: Boolean = false,
    val remoteStatus: RemoteInferenceStatus? = null,
    val remoteStatusError: String? = null,
    val pending: StoredPendingConfirmation? = null,
    /** Entries prepared by the assistant, one card each, waiting for the user's Save. */
    val entryDrafts: List<AssistantEntryDraft> = emptyList(),
    /** A plain progress line, such as the invoice scan stage. Model output never goes here. */
    val progressLabel: String = "",
    val error: String? = null,
    val settings: FinanceAssistantSettings = FinanceAssistantSettings(),
    val telemetry: AssistantSessionTelemetry = AssistantSessionTelemetry(),
    val lifetimeTelemetry: AssistantLifetimeTelemetry = AssistantLifetimeTelemetry(),
    /** Saves, undos and corrections over the kept turn traces (AI-11). */
    val traceSummary: AssistantTraceSummary = AssistantTraceSummary(0, 0, 0, 0, 0)
) {
    val inferenceAvailable: Boolean get() = runtimeInstalled || remoteConfigured
}

/** Where the assistant runs, for the chat header: "Your server" or "This phone · Gemma 4 E2B". */
fun AssistantUiState.engineLine(): String {
    val backend = telemetry.backend
    return when {
        // The server keeps its model name private, so the app does not guess one.
        backend.startsWith("Private server") -> "Your server"
        backend.isNotBlank() && backend != "Not connected" -> "This phone · " + telemetry.modelName
        !inferenceAvailable -> "Not set up"
        settings.inferenceLocation == FinanceAssistantInferenceLocation.ON_DEVICE -> "This phone"
        settings.inferenceLocation == FinanceAssistantInferenceLocation.PRIVATE_SERVER -> "Your server"
        remoteConfigured -> "Your server, or this phone when it is offline"
        else -> "This phone"
    }
}

data class AssistantTraceEvent(
    val id: String = UUID.randomUUID().toString(),
    val timeMillis: Long = System.currentTimeMillis(),
    val label: String,
    val detail: String
)

data class AssistantSessionTelemetry(
    val modelId: String = "gemma-4-e2b-it",
    val modelName: String = "Gemma 4 E2B",
    val backend: String = "Not connected",
    val requestCount: Int = 0,
    val toolCallCount: Int = 0,
    val promptTokensProcessed: Int = 0,
    val cachedPromptTokens: Int = 0,
    val outputTokensGenerated: Int = 0,
    val totalTokensUsed: Int = 0,
    val estimatedContextTokens: Int = 0,
    val contextLimit: Int = 4_096,
    val lastGenerationMilliseconds: Long = 0,
    val totalGenerationMilliseconds: Long = 0,
    val lastTimeToFirstTokenMilliseconds: Long = 0,
    val lastQueueMilliseconds: Long = 0,
    val lastNetworkMilliseconds: Long = 0,
    val lastTokensPerSecond: Double = 0.0,
    val localRequestCount: Int = 0,
    val remoteRequestCount: Int = 0,
    val trace: List<AssistantTraceEvent> = emptyList()
)

class FinanceAssistantController(
    context: Context,
    private val scope: CoroutineScope,
    private val repository: FinanceRepository = FinanceRepository.get(context)
) {
    private val appContext = context.applicationContext
    private val runtime = AiRuntimeClient(appContext)
    private val remote = RemoteResponsesClient(appContext)
    private val store = AssistantLocalStore(appContext)
    private val settingsStore = FinanceAssistantSettingsStore(appContext)
    private val telemetryStore = AssistantTelemetryStore(appContext)
    private val traceStore = AssistantTraceStore(appContext)
    /** The trace of the turn that is running, and the turn that prepared each card. */
    private var currentTurn: AssistantTurnTrace? = null
    private val draftTurns = mutableMapOf<String, String>()
    private val tools = FinanceAssistantTools(repository)
    private val _state = MutableStateFlow(
        AssistantUiState(
            runtimeInstalled = runtime.isInstalled(),
            remoteConfigured = remote.isConfigured(),
            settings = settingsStore.load(),
            lifetimeTelemetry = telemetryStore.load(),
            traceSummary = AssistantTraces.summary(traceStore.load())
        )
    )
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()
    private var inferenceSession: AiInferenceSession? = null
    /** The chat itself. Engine chats come and go (a switch, a restart, a failed turn); this stays until Clear. */
    private val transcript = ChatTranscript()
    /** The open session runs on the private server, whose model can be unloaded between turns. */
    private var sessionOnServer = false
    /** What the user and the app did since the last turn, in order; the next turn tells the model (AssistantAppEvents). */
    private val appEvents = mutableListOf<String>()

    /** Shows [cards]. A waiting card that is not among them is closed unsaved, and the model is told. */
    private fun showCards(cards: List<AssistantEntryDraft>) {
        val kept = cards.map { it.id }.toSet()
        _state.value.entryDrafts.filterNot { it.id in kept }.forEach { appEvents += AssistantAppEvents.replaced(it) }
        _state.value = _state.value.copy(entryDrafts = cards)
    }
    // The ledger overview already in the current session, so it is sent again only when it changes.
    private var overviewSession: AiInferenceSession? = null
    /** The tools the open session's model has: the core set on this phone, all of them on the server. */
    private var sessionToolSet = AssistantToolSet.FULL
    private var overviewSent: String? = null
    private var activeJob: Job? = null

    /** Applies a basic app setting for the assistant; the ViewModel sets it, since it owns the setters. */
    var settingApplier: ((key: String, value: String) -> Boolean)? = null

    init {
        scope.launch(Dispatchers.IO) {
            val id = store.latestConversationId() ?: UUID.randomUUID().toString().also {
                store.openConversation(it, "Assistant", System.currentTimeMillis())
            }
            val messages = store.messages(id).mapNotNull { stored ->
                val role = when (stored.role) {
                    "USER" -> AssistantMessageRole.USER
                    "ASSISTANT" -> AssistantMessageRole.ASSISTANT
                    else -> null
                } ?: return@mapNotNull null
                AssistantUiMessage(stored.id, role, stored.content, stored.state == "AUTHORITATIVE", SavedRecordRef.decode(stored.savedRecord), AssistantUndo.decode(stored.undo))
            }
            // Confirmations from older builds used a different command path. Retire them;
            // entries prepared now live only in memory until the user taps Save.
            store.activePending(id)?.let { store.setPendingState(it.id, "CANCELLED") }
            _state.value = _state.value.copy(conversationId = id, messages = messages, pending = null)
        }
    }

    fun refreshRuntimeStatus() {
        val configured = remote.isConfigured()
        _state.value = _state.value.copy(
            runtimeInstalled = runtime.isInstalled(),
            remoteConfigured = configured,
            remoteStatus = _state.value.remoteStatus.takeIf { configured },
            remoteStatusError = _state.value.remoteStatusError.takeIf { configured }
        )
        if (configured) testRemoteInference()
    }

    fun testRemoteInference() {
        if (!remote.isConfigured()) {
            _state.value = _state.value.copy(remoteConfigured = false, remoteStatus = null, remoteStatusError = "Sign in to Venusta sync first")
            return
        }
        scope.launch {
            runCatching { remote.status() }
                .onSuccess { _state.value = _state.value.copy(remoteConfigured = true, remoteStatus = it, remoteStatusError = null) }
                .onFailure { _state.value = _state.value.copy(remoteConfigured = true, remoteStatus = null, remoteStatusError = serverError(it)) }
        }
    }

    fun resetLifetimeTelemetry() {
        _state.value = _state.value.copy(lifetimeTelemetry = telemetryStore.reset())
    }

    fun openRuntimeApp(): Boolean = runtime.openRuntime()

    fun updateSettings(value: FinanceAssistantSettings) {
        val bounded = value.copy(
            systemPrompt = value.systemPrompt.take(32_000),
            contextTokens = value.contextTokens.coerceIn(512, 16_384),
            maxOutputTokens = value.maxOutputTokens.coerceIn(64, 1_024),
            temperature = value.temperature.coerceIn(0.0, 2.0),
            topK = value.topK.coerceIn(1, 128),
            topP = value.topP.coerceIn(0.01, 1.0),
            maxToolCalls = value.maxToolCalls.coerceIn(1, 10)
        )
        settingsStore.save(bounded)
        // The engine chat closes; the next turn opens one with these settings and the whole transcript,
        // so a change of place (phone or server) keeps the conversation.
        activeJob?.cancel()
        scope.launch {
            inferenceSession?.close()
            inferenceSession = null
            _state.value = _state.value.copy(
                settings = bounded,
                busy = false,
                partial = "",
                telemetry = AssistantSessionTelemetry(contextLimit = bounded.contextTokens)
            )
        }
    }

    fun restoreSettings() = updateSettings(settingsStore.restoreDefaults())

    /**
     * Switches between this phone and the server from the chat. The conversation stays: the next turn opens a
     * chat on the new place with the whole transcript.
     */
    fun switchLocation(location: FinanceAssistantInferenceLocation) {
        val settings = _state.value.settings
        if (_state.value.busy || settings.inferenceLocation == location) return
        updateSettings(settings.copy(inferenceLocation = location))
    }

    fun send(text: String, screen: String, financeState: FinanceState) {
        val clean = text.trim().take(2_000)
        if (clean.isBlank() || _state.value.busy) return
        // Busy is set before the coroutine starts, so a quick second tap cannot send the turn twice.
        _state.value = _state.value.copy(busy = true, partial = "", error = null)
        activeJob = scope.launch {
            try {
                ensureConversation()
                val message = AssistantUiMessage(UUID.randomUUID().toString(), AssistantMessageRole.USER, clean)
                _state.value = _state.value.copy(messages = _state.value.messages + message)
                withContext(Dispatchers.IO) { store.saveMessage(message.id, _state.value.conversationId, "USER", clean, "DELIVERED", message.id, System.currentTimeMillis()) }
                try {
                    runToolLoop(clean, screen, financeState)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    // A failed turn can leave the session full, closed, disconnected, or
                    // waiting on an unanswered tool call. Open a fresh one next time.
                    runCatching { inferenceSession?.close() }
                    inferenceSession = null
                    val error = userError(failure)
                    addAssistantMessage(error, authoritative = false)
                    _state.value = _state.value.copy(error = error)
                }
            } finally {
                _state.value = _state.value.copy(busy = false, partial = "", progressLabel = "")
            }
        }
    }

    /**
     * The ViewModel saves the draft through the normal Finance checks, then reports here. With the ledger
     * [before] the save, the message keeps exactly what changed, so Undo can put it back later.
     */
    fun entrySaved(before: com.venusta.app.data.FinanceState?, draft: AssistantEntryDraft, saved: Boolean, detail: String = "", record: SavedRecordRef? = null, currencyCode: String = "") {
        if (_state.value.entryDrafts.none { it.id == draft.id }) return
        if (saved) {
            _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.filterNot { it.id == draft.id })
            appEvents += AssistantAppEvents.saved(draft, record?.id)
        }
        val changes = if (saved && before != null) LedgerRecords.diff(before, repository.state.value) else emptyList()
        scope.launch {
            val text = when {
                saved && draft.change != null -> draft.change.doneText() + detail.let { if (it.isBlank()) "" else " $it" }
                saved && record != null -> savedSummary(draft) { money(it, currencyCode) } + detail.let { if (it.isBlank()) "" else " $it" }
                saved -> "Saved to your ledger." + detail.let { if (it.isBlank()) "" else " $it" }
                draft.change != null -> "Venusta could not make this change. ${detail.ifBlank { "Check it in the app." }}"
                else -> "Venusta could not save this entry. ${detail.ifBlank { "Open Review to correct it." }}"
            }
            val messageId = UUID.randomUUID().toString()
            if (saved) draftTurns.remove(draft.id)?.let { turnId ->
                val now = System.currentTimeMillis()
                changeTraces { AssistantTraces.saved(it, turnId, record?.id, messageId, now) }
            }
            addAssistantMessage(text, authoritative = false, saved = record, undo = changes.takeIf { it.isNotEmpty() }?.let { AssistantUndo(text, records = it) }, id = messageId)
        }
    }

    /** Applies a setting the assistant changed, and reports it with Undo. */
    private suspend fun applySetting(change: AssistantSettingChange) {
        val applied = settingApplier?.invoke(change.key, change.after) == true
        val text = if (applied) change.doneText() else "Venusta could not change ${change.label}."
        addAssistantMessage(text, authoritative = false, undo = if (applied) AssistantUndo(text, settingKey = change.key, settingBefore = change.before, settingAfter = change.after) else null)
    }

    fun undoFor(messageId: String): AssistantUndo? = _state.value.messages.firstOrNull { it.id == messageId }?.undo

    /** The change behind [messageId] was undone: its button becomes "Undone", and the chat says so. */
    fun markUndone(messageId: String) {
        val message = _state.value.messages.firstOrNull { it.id == messageId } ?: return
        val undone = message.undo?.copy(undone = true) ?: return
        _state.value = _state.value.copy(messages = _state.value.messages.map { if (it.id == messageId) it.copy(undo = undone) else it })
        changeTraces { AssistantTraces.undone(it, messageId) }
        appEvents += AssistantAppEvents.undone(undone.label)
        scope.launch {
            withContext(Dispatchers.IO) { store.saveUndo(messageId, undone.encode()) }
            addAssistantMessage("Undid \u201c" + undone.label.removePrefix("Saved ").replaceFirstChar(Char::lowercase).substringBefore(" Tap Edit").removeSuffix(".") + "\u201d.", authoritative = true)
        }
    }

    fun undoFailed(reason: String) {
        scope.launch { addAssistantMessage(reason, authoritative = false) }
    }

    /** The user picked another account on the card. Finance checks it again on Save. */
    fun changeDraftAccount(draftId: String, accountId: String, accountName: String) {
        _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.map { draft ->
            if (draft.id != draftId) draft else draft.copy(
                accountId = accountId, accountName = accountName,
                warnings = draft.warnings.filterNot { it.startsWith("No account was named") || it == "There is no active account." }
            )
        })
    }

    fun changeDraftCategory(draftId: String, proposal: String, chosen: String) {
        _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.map { if (it.id == draftId) it.withCategory(proposal, chosen) else it })
    }

    /** Cancels one card, or every card and any pending action when [draftId] is null. */
    fun cancelPending(draftId: String? = null) {
        val before = _state.value.entryDrafts
        val remaining = if (draftId == null) emptyList() else before.filterNot { it.id == draftId }
        _state.value = _state.value.copy(pending = if (draftId == null) null else _state.value.pending, entryDrafts = remaining)
        before.filterNot { it in remaining }.forEach { appEvents += AssistantAppEvents.cancelled(it) }
        if (remaining.size < before.size) scope.launch { addAssistantMessage("Cancelled. Nothing was saved.", false) }
    }

    /**
     * Reads an invoice photo with the same pipeline as Scan invoice. When Nimbus AI is installed,
     * the vision model and OCR read it independently and their totals are compared.
     */
    fun scanPhoto(uri: Uri, financeState: FinanceState, mode: InvoiceScanMode) {
        if (_state.value.busy) return
        showCards(emptyList())
        _state.value = _state.value.copy(busy = true, progressLabel = "Reading the invoice", error = null)
        activeJob = scope.launch {
            try {
                ensureConversation()
                val message = AssistantUiMessage(UUID.randomUUID().toString(), AssistantMessageRole.USER, "Invoice photo")
                _state.value = _state.value.copy(messages = _state.value.messages + message)
                withContext(Dispatchers.IO) { store.saveMessage(message.id, _state.value.conversationId, "USER", message.text, "DELIVERED", message.id, System.currentTimeMillis()) }
                // Scanned documents start as expenses, so lines get expense categories; Review can switch to Income.
                val categories = financeState.availableExpenseCategories()
                val scanMode = if (runtime.isInstalled()) InvoiceScanMode.LOCAL_VISION_AI else mode
                OnDeviceInvoiceScanner(appContext).scan(
                    uri, categories, financeState.categoryHistoryExamples(), scanMode,
                    currencyCode = financeState.currencyCode
                ) { progress ->
                    _state.value = _state.value.copy(progressLabel = progress.stage.title)
                }.onSuccess { analysis ->
                    val draft = invoiceDraft(analysis, uri, financeState)
                    showCards(listOf(draft))
                    appEvents += AssistantAppEvents.photoCard(draft)
                    addAssistantMessage(entryReadyMessage(draft) { money(it, financeState.currencyCode) } +
                        if (draft.canSaveDirectly) "" else " Some details need your review first.", authoritative = false)
                }.onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    addAssistantMessage(failure.message ?: "This invoice could not be read. Try a sharper photo.", false)
                }
            } finally {
                _state.value = _state.value.copy(busy = false, partial = "", progressLabel = "")
            }
        }
    }

    fun clearConversation() {
        activeJob?.cancel()
        scope.launch {
            inferenceSession?.close()
            inferenceSession = null
            transcript.clear()
            val oldId = _state.value.conversationId
            withContext(Dispatchers.IO) {
                if (oldId.isNotBlank()) store.closeAndClear(oldId, System.currentTimeMillis())
                // Issue #19: the turn traces go with the chat.
                traceStore.clear()
            }
            draftTurns.clear()
            appEvents.clear()
            val id = UUID.randomUUID().toString()
            withContext(Dispatchers.IO) { store.openConversation(id, "Assistant", System.currentTimeMillis()) }
            val settings = settingsStore.load()
            _state.value = AssistantUiState(
                conversationId = id,
                runtimeInstalled = runtime.isInstalled(),
                remoteConfigured = remote.isConfigured(),
                settings = settings,
                telemetry = AssistantSessionTelemetry(contextLimit = settings.contextTokens),
                lifetimeTelemetry = telemetryStore.load(),
                traceSummary = AssistantTraces.summary(traceStore.load())
            )
        }
    }

    fun shutdown() {
        activeJob?.cancel()
        scope.launch { inferenceSession?.close(); inferenceSession = null }
    }

    private suspend fun ensureConversation() {
        if (_state.value.conversationId.isNotBlank()) return
        val id = UUID.randomUUID().toString()
        withContext(Dispatchers.IO) { store.openConversation(id, "Assistant", System.currentTimeMillis()) }
        _state.value = _state.value.copy(conversationId = id)
    }

    private suspend fun ensureInferenceSession(overview: String? = null): AiInferenceSession {
        inferenceSession?.let { open ->
            // The server unloads an idle model even while the chat keeps its session; wait for it to load again.
            if (sessionOnServer) awaitServerModel()
            return open
        }
        sessionOnServer = false
        val settings = _state.value.settings
        // ADR 0013: both targets take the same Responses chat. The model, context and sampling are set in Nimbus AI
        // or on the server dashboard. The overview is the chat's first message, so user turns stay short requests.
        val config = AiRuntimeSessionConfig(
            clientName = "Venusta assistant",
            systemPrompt = "",
            contextTokens = settings.contextTokens,
            sessionId = _state.value.conversationId,
            transcript = transcript
        )
        // The phone's model gets the core tools; the server's model gets every tool.
        // Nimbus AI holds back room for the reply in its context; the assistant's own reply limit keeps that small.
        val onDeviceConfig = assistantNativeSessionConfig(config, settings, overview, AssistantToolSet.CORE)
            .copy(maxOutputTokens = settings.maxOutputTokens)
        val serverConfig = assistantNativeSessionConfig(config, settings, overview, AssistantToolSet.FULL)
        var toolSet = AssistantToolSet.FULL
        val opened = when (settings.inferenceLocation) {
            FinanceAssistantInferenceLocation.ON_DEVICE -> {
                trace("Session", "Opening a chat on Nimbus AI with the model active there")
                toolSet = AssistantToolSet.CORE
                runtime.openSession(onDeviceConfig)
            }
            FinanceAssistantInferenceLocation.PRIVATE_SERVER -> {
                require(remote.isConfigured()) { "Sign in to your private Venusta server before using server inference" }
                // After a quiet spell the server unloads its model; the first request loads it again (about 15 s).
                val status = awaitServerModel()
                sessionOnServer = true
                _state.value = _state.value.copy(
                    remoteStatus = status,
                    remoteStatusError = null,
                    telemetry = _state.value.telemetry.copy(contextLimit = status.contextLimit)
                )
                trace("Session", "Opening a chat on the private server")
                remote.openSession(serverConfig)
            }
            FinanceAssistantInferenceLocation.AUTOMATIC -> {
                val remoteAttempt = if (remote.isConfigured()) runCatching {
                    val status = remote.status(quick = true)
                    require(status.ready) { "Private inference is preparing. Try again shortly." }
                    _state.value = _state.value.copy(
                        remoteStatus = status,
                        remoteStatusError = null,
                        telemetry = _state.value.telemetry.copy(contextLimit = status.contextLimit)
                    )
                    trace("Session", "Automatic mode selected the private server")
                    sessionOnServer = true
                    remote.openSession(serverConfig)
                } else null
                remoteAttempt?.getOrNull() ?: run {
                    remoteAttempt?.exceptionOrNull()?.let {
                        trace("Fallback", "Private server was unavailable before session start; using this phone")
                        _state.value = _state.value.copy(remoteStatusError = serverError(it))
                    }
                    require(runtime.isInstalled()) {
                        remoteAttempt?.exceptionOrNull()?.message
                            ?: "Install Nimbus AI or sign in to a private Venusta server"
                    }
                    trace("Session", "Opening a chat on Nimbus AI with the model active there")
                    toolSet = AssistantToolSet.CORE
                    runtime.openSession(onDeviceConfig)
                }
            }
        }
        return opened.also {
            inferenceSession = it
            sessionToolSet = toolSet
            // Nimbus AI sets the context size, not the app's setting; show the real one from the start.
            if (!sessionOnServer && it.contextLimit > 0) {
                _state.value = _state.value.copy(telemetry = _state.value.telemetry.copy(contextLimit = it.contextLimit))
            }
            if (overview != null) {
                overviewSession = it
                overviewSent = overview
                trace("Context", "Gave the session a ledger overview: accounts, balances, loans, investments and categories")
            }
        }
    }

    private suspend fun runToolLoop(userText: String, screen: String, financeState: FinanceState) {
        val overview = FinanceAssistantTools.ledgerOverview(financeState, LocalDate.now())
        if (inferenceSession == null) stage(AssistantStage.LOADING)
        val session = ensureInferenceSession(overview)
        stage(AssistantStage.THINKING)
        // Within a session, only a changed ledger is sent again, as a short update.
        val sendUpdate = overviewSession !== session || overviewSent != overview
        val request = assistantTurnRequest(
            financeState, screen, LocalDate.now(), repository.syncState.value.pending.size,
            overview.takeIf { sendUpdate }, userText, appEvents.toList()
        )
        appEvents.clear()
        if (sendUpdate) {
            overviewSession = session
            overviewSent = overview
            trace("Context", "The ledger changed; sent the new overview")
        }
        trace("Model", "Understanding the request on the ${screen.lowercase()} screen")
        val settings = _state.value.settings
        val runner = AssistantTurnRunner(
            tools, settings.maxToolCalls,
            // The real window, less the reply room, the prompt and the tool definitions that every request carries.
            assistantToolResultLimit(
                session.contextLimit.takeIf { it > 0 } ?: settings.contextTokens, settings.maxOutputTokens,
                settings.systemPrompt.length + AssistantToolServer.responsesTools(AssistantToolServer.definitions(sessionToolSet)).length
            ),
            sessionToolSet
        )
        // Cards from this turn replace unsaved cards from an earlier one.
        val turnDrafts = mutableListOf<AssistantEntryDraft>()
        val started = System.currentTimeMillis()
        currentTurn = AssistantTurnTrace(
            id = UUID.randomUUID().toString(), startedAtMillis = started,
            promptVersion = FinanceAssistantSettingsStore.PROMPT_CONTRACT_VERSION,
            modelId = _state.value.telemetry.modelId, backend = _state.value.telemetry.backend,
            contextTokens = settings.contextTokens, maxOutputTokens = settings.maxOutputTokens, maxToolCalls = settings.maxToolCalls
        )
        val outcome = try { runner.run(session, request, userText, _state.value.conversationId, object : AssistantTurnListener {
            override fun onDelta(text: String) {
                _state.value = _state.value.copy(partial = (_state.value.partial + text).takeLast(4_000), progressLabel = AssistantStage.WRITING)
            }
            override fun onUsage(usage: AiInferenceUsage) {
                currentTurn = currentTurn?.let {
                    it.copy(
                        modelId = usage.modelId.ifBlank { it.modelId }, backend = usage.backend.ifBlank { it.backend },
                        inputTokens = it.inputTokens + usage.promptTokens, outputTokens = it.outputTokens + usage.outputTokens,
                        peakContextTokens = maxOf(it.peakContextTokens, usage.estimatedContextTokens),
                        contextLimit = usage.contextLimit.takeIf { limit -> limit > 0 } ?: it.contextLimit
                    )
                }
                recordUsage(usage)
            }
            override fun onToolDone(name: String, arguments: JSONObject, resultCharacters: Int, status: String) {
                currentTurn = currentTurn?.let { it.copy(tools = it.tools + AssistantToolTrace(name, arguments.toString().take(500), resultCharacters, status)) }
            }
            override fun onTrace(label: String, detail: String) = trace(label, detail)
            override fun onToolCall(name: String, arguments: JSONObject) {
                _state.value = _state.value.copy(
                    progressLabel = AssistantStage.forTool(name),
                    telemetry = _state.value.telemetry.copy(toolCallCount = _state.value.telemetry.toolCallCount + 1)
                )
            }
            override fun onToolResult(draft: AssistantEntryDraft?) {
                _state.value = _state.value.copy(partial = "", progressLabel = AssistantStage.THINKING)
                // A setting is applied when the turn ends; it never shows as a card.
                if (draft != null && draft.setting == null) {
                    turnDrafts += draft
                    showCards(turnDrafts.toList())
                }
            }
        }, knownFacts = overview) } catch (failure: Throwable) {
            finishTurn("error", emptyList(), started)
            throw failure
        }
        finishTurn(
            when (outcome) {
                is AssistantTurnOutcome.Answer -> "answer"
                is AssistantTurnOutcome.Clarification -> "clarification"
                is AssistantTurnOutcome.Entries -> "entries"
            },
            (outcome as? AssistantTurnOutcome.Entries)?.drafts?.filter { it.setting == null }.orEmpty(), started
        )
        when (outcome) {
            is AssistantTurnOutcome.Answer -> addAssistantMessage(outcome.text, outcome.authoritative)
            is AssistantTurnOutcome.Clarification -> addAssistantMessage(outcome.text, false)
            is AssistantTurnOutcome.Entries -> {
                val cards = outcome.drafts.filter { it.setting == null }
                showCards(cards)
                outcome.drafts.mapNotNull { it.setting }.forEach { applySetting(it) }
                if (cards.isNotEmpty()) addAssistantMessage(entriesReadyMessage(cards) { money(it, financeState.currencyCode) }, authoritative = false)
                outcome.question?.let { addAssistantMessage(it, false) }
            }
        }
    }

    /** Keeps the finished turn's trace (AI-03). The trace never holds credentials. */
    private fun finishTurn(outcome: String, cards: List<AssistantEntryDraft>, started: Long) {
        val turn = currentTurn ?: return
        currentTurn = null
        cards.forEach { draftTurns[it.id] = turn.id }
        val finished = turn.copy(outcome = outcome, cards = cards.size, milliseconds = System.currentTimeMillis() - started)
        changeTraces { AssistantTraces.upsert(it, finished) }
    }

    private fun changeTraces(block: (List<AssistantTurnTrace>) -> List<AssistantTurnTrace>) {
        scope.launch(Dispatchers.IO) {
            val traces = traceStore.change(block)
            _state.value = _state.value.copy(traceSummary = AssistantTraces.summary(traces))
        }
    }

    /** The user edited or deleted a record; soon after an assistant save, that counts as a correction (AI-11). */
    fun recordEdited(recordId: String) {
        val now = System.currentTimeMillis()
        changeTraces { AssistantTraces.edited(it, recordId, now) }
    }

    private suspend fun addAssistantMessage(text: String, authoritative: Boolean, saved: SavedRecordRef? = null, undo: AssistantUndo? = null, id: String = UUID.randomUUID().toString()) {
        val clean = text.trim().take(4_000)
        if (clean.isBlank()) return
        val message = AssistantUiMessage(id, AssistantMessageRole.ASSISTANT, clean, authoritative, saved, undo)
        _state.value = _state.value.copy(messages = _state.value.messages + message)
        withContext(Dispatchers.IO) {
            store.saveMessage(message.id, _state.value.conversationId, "ASSISTANT", clean, if (authoritative) "AUTHORITATIVE" else "DELIVERED", null, System.currentTimeMillis(), saved?.encode(), undo?.encode())
        }
    }

    /** A turn's failure, worded for where it ran: the server, or Nimbus AI on this phone. */
    private fun userError(failure: Throwable): String = assistantErrorText(
        failure,
        onServer = sessionOnServer || _state.value.settings.inferenceLocation == FinanceAssistantInferenceLocation.PRIVATE_SERVER
    )

    /** A failure while asking the server for its status, which is always the server's. */
    private fun serverError(failure: Throwable): String = assistantErrorText(failure, onServer = true)

    private fun stage(label: String) { _state.value = _state.value.copy(progressLabel = label) }

    /** Waits until the server's model is loaded, showing that in the chat while it loads. */
    private suspend fun awaitServerModel(): RemoteInferenceStatus {
        var shown = false
        return try {
            waitForServerModel({ remote.status() }) {
                shown = true
                _state.value = _state.value.copy(progressLabel = SERVER_PREPARING_LABEL)
            }
        } finally {
            if (shown) _state.value = _state.value.copy(progressLabel = "")
        }
    }

    private fun recordUsage(usage: AiInferenceUsage) {
        val current = _state.value.telemetry
        val remoteRequest = usage.backend.contains("Private server", ignoreCase = true)
        val lifetime = telemetryStore.record(usage)
        _state.value = _state.value.copy(telemetry = current.copy(
            modelId = usage.modelId.ifBlank { current.modelId },
            modelName = usage.modelName.ifBlank { current.modelName },
            backend = usage.backend.ifBlank { current.backend },
            requestCount = current.requestCount + 1,
            promptTokensProcessed = current.promptTokensProcessed + usage.promptTokens,
            cachedPromptTokens = current.cachedPromptTokens + usage.cachedPromptTokens,
            outputTokensGenerated = current.outputTokensGenerated + usage.outputTokens,
            totalTokensUsed = current.totalTokensUsed + usage.totalTokens,
            estimatedContextTokens = usage.estimatedContextTokens,
            contextLimit = usage.contextLimit.takeIf { it > 0 } ?: current.contextLimit,
            lastGenerationMilliseconds = usage.generationMilliseconds,
            totalGenerationMilliseconds = current.totalGenerationMilliseconds + usage.generationMilliseconds,
            lastTimeToFirstTokenMilliseconds = usage.timeToFirstTokenMilliseconds,
            lastQueueMilliseconds = usage.queueMilliseconds,
            lastNetworkMilliseconds = usage.networkMilliseconds,
            lastTokensPerSecond = usage.tokensPerSecond,
            localRequestCount = current.localRequestCount + if (remoteRequest) 0 else 1,
            remoteRequestCount = current.remoteRequestCount + if (remoteRequest) 1 else 0
        ), lifetimeTelemetry = lifetime)
    }

    private fun trace(label: String, detail: String) {
        val current = _state.value.telemetry
        _state.value = _state.value.copy(
            telemetry = current.copy(trace = (current.trace + AssistantTraceEvent(label = label, detail = detail)).takeLast(40))
        )
    }
}

/**
 * True when every number in the answer also appears in the Finance tool results,
 * ignoring thousands separators. Only then is the answer labelled as calculated by Finance.
 */
/** The same format as the entry card, so the message and the card show one amount the same way. */
private fun money(minor: Long, currencyCode: String): String = com.venusta.app.ui.money(minor, currencyCode)

/** Turns a scanned invoice into a draft. Only a clean, balanced scan can be saved with one tap. */
/**
 * The account a scanned document was paid from, read from its payment line: "CASH" picks the cash
 * account, "VISA ***** 4821" an account named Visa. With no clear match, the first active account.
 */
internal fun photoAccount(paymentMethod: String, accounts: List<com.venusta.app.data.FinancialAccount>): com.venusta.app.data.FinancialAccount? {
    val active = accounts.filter { it.active }
    val method = paymentMethod.lowercase()
    fun named(word: String) = active.firstOrNull { Regex("\\b${Regex.escape(word)}\\b").containsMatchIn(it.name.lowercase()) }
    val brand = Regex("\\b(visa|mastercard|amex|maestro|rupay|paypal)\\b").find(method)?.value
    val match = when {
        Regex("\\b(cash|barzahlung|bar bezahlt)\\b|^bar\\b").containsMatchIn(method) ->
            active.firstOrNull { it.type == com.venusta.app.data.FinancialAccountType.CASH }
        brand != null -> named(brand)
            ?: active.filter { it.type == com.venusta.app.data.FinancialAccountType.CREDIT_CARD }.singleOrNull()?.takeIf { "credit" in method }
        "credit" in method -> active.filter { it.type == com.venusta.app.data.FinancialAccountType.CREDIT_CARD }.singleOrNull()
        else -> null
    }
    return match ?: active.firstOrNull()
}

internal fun invoiceDraft(analysis: InvoiceAnalysis, uri: Uri?, state: FinanceState): AssistantEntryDraft {
    val account = photoAccount(analysis.paymentMethod, state.financialAccounts)
    val type = if (analysis.suggestedRecordType == ScannedRecordType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
    val warnings = buildList {
        addAll(analysis.warnings)
        if (!analysis.balancesExactly) add("The items do not add up to the printed total.")
        if (analysis.suggestedRecordType !in setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME)) {
            add("This looks like a ${analysis.suggestedRecordType.label.lowercase()}, not a plain expense or income.")
        }
        if (account == null) add("There is no active account.")
    }.distinct()
    val categories = analysis.lines.map { it.category }.distinctBy { it.lowercase() }
    return AssistantEntryDraft(
        source = AssistantEntrySource.PHOTO, type = type, amountMinor = analysis.totalMinor,
        category = categories.singleOrNull() ?: "Mixed", accountId = account?.id.orEmpty(), accountName = account?.name.orEmpty(),
        date = analysis.date, note = analysis.merchant, paymentMethod = analysis.paymentMethod,
        minuteOfDay = analysis.transactionMinuteOfDay, lines = analysis.lines, imageUri = uri,
        warnings = warnings, totalCrossChecked = analysis.totalCrossChecked, analysis = analysis
    )
}

private val numberPattern = Regex("\\d[\\d,]*(?:\\.\\d+)?")

private fun numbersIn(text: String): Set<java.math.BigDecimal> = numberPattern.findAll(text)
    .mapNotNull { it.value.replace(",", "").toBigDecimalOrNull()?.stripTrailingZeros() }.toSet()

/** Whether every number of [message] is a whole number of [toolResults]: 60 is not in 160.00, and 12 is 12.00. */
internal fun numbersAreGrounded(message: String, toolResults: String): Boolean = numbersIn(toolResults).containsAll(numbersIn(message))

/** An amount of money: a number beside a currency symbol or code, or one with two decimals. Dates and counts are not. */
private val moneyPattern = Regex(
    "(?:[€$£¥₹]|\\b[A-Z]{3})\\s?(\\d[\\d,]*(?:\\.\\d+)?)|(\\d[\\d,]*(?:\\.\\d+)?)\\s?(?:[€$£¥₹]|[A-Z]{3}\\b)|\\b(\\d[\\d,]*\\.\\d{2})\\b"
)

/** Whether [message] states an amount of money that [known] does not contain. */
internal fun statesUnknownMoney(message: String, known: String): Boolean {
    val amounts = moneyPattern.findAll(message).map { match -> match.groupValues.drop(1).first(String::isNotEmpty) }.joinToString(" ")
    return amounts.isNotEmpty() && !numbersAreGrounded(amounts, known)
}

internal fun directiveRepairRequest(failure: Throwable?): String {
    val error = jsonString(failure?.message?.take(160) ?: "Invalid assistant directive")
    val instruction = jsonString(
        "Output exactly one JSON object and nothing else. Use {\"type\":\"tool_call\",\"id\":\"1\",\"name\":\"tool\",\"arguments\":{}} " +
            "or {\"type\":\"final\",\"message\":\"answer\"} or {\"type\":\"clarification\",\"message\":\"question\"}. Retry the same request."
    )
    return "{\"protocol_error\":$error,\"instruction\":$instruction}"
}

private fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    value.forEach { character ->
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (character.code < 0x20) append("\\u%04x".format(character.code)) else append(character)
        }
    }
    append('"')
}

/**
 * What the chat says when a turn fails. Network failures get a plain cause and fix instead of
 * Android's own wording, such as "No address associated with hostname".
 */
internal fun assistantErrorText(failure: Throwable, onServer: Boolean = true): String {
    val chain = generateSequence(failure) { it.cause }.take(8).toList()
    return when {
        // On this phone the assistant talks to Nimbus AI, so a network failure is never the server's.
        !onServer && chain.any { it is java.net.SocketTimeoutException } ->
            "Nimbus AI on this phone took too long to answer. Try again; if it happens again, open Nimbus AI and check that its model is ready."
        !onServer && chain.any { it is java.net.ConnectException } ->
            "Nimbus AI on this phone isn't answering. Open Nimbus AI once, then try again."
        chain.any { it is java.net.UnknownHostException } ->
            "I can't find your server on the network. If it runs on Tailscale, turn Tailscale on in this phone. Or tap **Your server** above and switch to **This phone**."
        chain.any { it is java.net.SocketTimeoutException } ->
            "Your server took too long to answer. Try again, or tap **Your server** above and switch to **This phone**."
        chain.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException } ->
            "Your server isn't answering. Check that it is running on your computer, or tap **Your server** above and switch to **This phone**."
        chain.any { it is javax.net.ssl.SSLException } ->
            "The secure connection to your server failed. Check the server address in Settings → Sync & backup."
        else -> failure.message?.substringAfterLast(": ")?.take(300)?.ifBlank { null }
            ?: "The assistant could not complete that request safely"
    }
}

internal const val SERVER_PREPARING_LABEL = AssistantStage.LOADING
internal const val SERVER_STILL_PREPARING = "Your server is still loading its model. Try again in a minute, or tap **Your server** above and switch to **This phone**."

/**
 * Asks the server until its model is ready, calling [onWaiting] once when it is not, for up to [limitMs].
 * Fails with [SERVER_STILL_PREPARING] if the model is still not ready then.
 */
internal suspend fun waitForServerModel(
    check: suspend () -> RemoteInferenceStatus,
    limitMs: Long = 120_000,
    stepMs: Long = 2_000,
    pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    onWaiting: () -> Unit
): RemoteInferenceStatus {
    var waited = 0L
    var told = false
    while (true) {
        val status = check()
        if (status.ready) return status
        if (waited >= limitMs) error(SERVER_STILL_PREPARING)
        if (!told) { onWaiting(); told = true }
        pause(stepMs)
        waited += stepMs
    }
}

/** The status line under the chat while the assistant works: what the model is doing now. */
internal object AssistantStage {
    const val LOADING = "Loading the model"
    const val THINKING = "Thinking"
    const val WRITING = "Writing"

    fun forTool(name: String): String = when {
        name == "find_activity" -> "Searching your entries"
        name == "get_details" -> "Checking your records"
        name == "edit_entry" || name == "delete_entry" -> "Preparing the change"
        name == "set_budget" -> "Setting the budget"
        name == "change_setting" -> "Changing the setting"
        name.startsWith("add_") || name.startsWith("propose_") -> "Preparing the entry"
        else -> "Checking your records"
    }
}
