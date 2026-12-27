package com.venusta.app.assistant

import android.content.Context
import android.net.Uri
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.ai.AiRuntimeClient
import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.ai.ChatTranscript
import com.venusta.app.ai.RemoteInferenceStatus
import com.venusta.app.ai.RemoteResponsesClient
import com.venusta.app.data.AssistantLocalStore
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.invoice.OnDeviceInvoiceScanner
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ledger.availableExpenseCategories
import com.venusta.app.ledger.categoryHistoryExamples
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    private val checkedReply = CheckedReply()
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
                AssistantUiMessage(stored.id, role, stored.content, stored.state == "AUTHORITATIVE", SavedRecordRef.decode(stored.savedRecord), AssistantUndo.decode(stored.undo), AssistantChart.decode(stored.chart))
            }
            // Confirmations from older builds used a different command path. Retire them;
            // entries prepared now live only in memory until the user taps Save.
            _state.value = _state.value.copy(conversationId = id, messages = messages)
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
                .onFailure { _state.value = _state.value.copy(remoteConfigured = true, remoteStatus = null, remoteStatusError = assistantErrorText(it)) }
        }
    }

    fun resetLifetimeTelemetry() {
        _state.value = _state.value.copy(lifetimeTelemetry = telemetryStore.reset())
    }

    fun openRuntimeApp(): Boolean = runtime.openRuntime()

    fun updateSettings(value: FinanceAssistantSettings) {
        settingsStore.save(value)
        // The engine chat closes; the next turn opens one with these settings and the whole transcript,
        // so a change of place (phone or server) keeps the conversation.
        activeJob?.cancel()
        scope.launch {
            inferenceSession?.close()
            inferenceSession = null
            _state.value = _state.value.copy(
                settings = value,
                busy = false,
                partial = "",
                telemetry = AssistantSessionTelemetry(contextLimit = ASSISTANT_CONTEXT_TOKENS)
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
                    val error = assistantErrorText(failure)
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
     * A [reviewed] entry may differ from its card, because the user could change every value in the editor.
     */
    fun entrySaved(before: FinanceState?, draft: AssistantEntryDraft, saved: Boolean, detail: String = "", record: SavedRecordRef? = null, reviewed: Boolean = false) {
        if (_state.value.entryDrafts.none { it.id == draft.id }) return
        if (saved) {
            _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.filterNot { it.id == draft.id })
            appEvents += AssistantAppEvents.saved(draft, record?.id)
        }
        val changes = if (saved && before != null) LedgerRecords.diff(before, repository.state.value) else emptyList()
        scope.launch {
            val text = when {
                saved && reviewed -> "Saved to your ledger after your review." + detail.let { if (it.isBlank()) "" else " $it" }
                saved && draft.change != null -> draft.change.doneText() + detail.let { if (it.isBlank()) "" else " $it" }
                saved && record != null -> savedSummary(draft, repository.state.value) + detail.let { if (it.isBlank()) "" else " $it" }
                saved -> "Saved to your ledger." + detail.let { if (it.isBlank()) "" else " $it" }
                draft.change != null -> "Venusta could not make this change. ${detail.ifBlank { "Check it in the app." }}"
                else -> "Venusta could not save this entry. ${detail.ifBlank { "Open Review to correct it." }}"
            }
            val messageId = UUID.randomUUID().toString()
            if (saved) draftTurns.remove(draft.id)?.let { turnId ->
                val now = System.currentTimeMillis()
                changeTraces { AssistantTraces.saved(it, turnId, record?.id, messageId, now) }
            }
            addAssistantMessage(text, authoritative = false, saved = record, undo = changes.takeIf { it.isNotEmpty() }?.let { AssistantUndo(if (reviewed) "the entry you reviewed" else entryDescription(draft, repository.state.value), records = it) }, id = messageId)
        }
    }

    /** Applies a setting the assistant changed, and reports it with Undo. */
    private suspend fun applySetting(change: AssistantSettingChange) {
        val applied = settingApplier?.invoke(change.key, change.after) == true
        val text = if (applied) change.doneText() else "Venusta could not change ${change.label}."
        addAssistantMessage(text, authoritative = false, undo = if (applied) AssistantUndo("the change of ${change.label}", settingKey = change.key, settingBefore = change.before, settingAfter = change.after) else null)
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
            addAssistantMessage("Undid ${undone.label}.", authoritative = true)
        }
    }

    fun undoFailed(reason: String) {
        scope.launch { addAssistantMessage(reason, authoritative = false) }
    }

    /** The user picked another account on the card. Finance checks it again on Save. */
    fun changeDraftAccount(draftId: String, accountId: String, accountName: String) {
        _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.map { draft ->
            if (draft.id != draftId) draft else draft.copy(
                // What arrived belonged to the other account's currency; Review asks for it again.
                accountId = accountId, accountName = accountName, receivedMinor = null,
                warnings = draft.warnings.filterNot { it.startsWith("No account was named") || it == "There is no active account." }
            )
        })
    }

    fun changeDraftCategory(draftId: String, proposal: String, chosen: String) {
        _state.value = _state.value.copy(entryDrafts = _state.value.entryDrafts.map { if (it.id == draftId) it.withCategory(proposal, chosen) else it })
    }

    /** Cancels one card, or every card when [draftId] is null. */
    fun cancelPending(draftId: String? = null) {
        val before = _state.value.entryDrafts
        val remaining = if (draftId == null) emptyList() else before.filterNot { it.id == draftId }
        _state.value = _state.value.copy(entryDrafts = remaining)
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
                    addAssistantMessage(entryReadyMessage(draft, financeState) +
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
            checkedReply.clear()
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
                telemetry = AssistantSessionTelemetry(contextLimit = ASSISTANT_CONTEXT_TOKENS),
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
        // Both places take the same chat (ADR 0013, ADR 0016). The model and its context are set in Nimbus AI or on the
        // server dashboard. The overview is the chat's first message, so user turns stay short requests.
        val config = AiRuntimeSessionConfig(
            clientName = "Venusta assistant",
            systemPrompt = "",
            contextTokens = ASSISTANT_CONTEXT_TOKENS,
            sessionId = _state.value.conversationId,
            transcript = transcript
        )
        // The phone's model gets the core tools; the server's model gets every tool.
        // Nimbus AI holds back room for the reply in its context; the assistant's own reply limit keeps that small.
        val onDeviceConfig = assistantSessionConfig(config, settings, overview, AssistantToolSet.CORE)
            .copy(maxOutputTokens = ASSISTANT_REPLY_TOKENS)
        val serverConfig = assistantSessionConfig(config, settings, overview, AssistantToolSet.FULL)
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
                        _state.value = _state.value.copy(remoteStatusError = assistantErrorText(it))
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
        val overview = AssistantPrompt.ledgerOverview(financeState, LocalDate.now())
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
                session.contextLimit.takeIf { it > 0 } ?: ASSISTANT_CONTEXT_TOKENS, ASSISTANT_REPLY_TOKENS,
                AssistantPrompt.systemPrompt(sessionToolSet).length + AssistantToolDefinitions.responsesTools(AssistantToolDefinitions.definitions(sessionToolSet)).length
            ),
            sessionToolSet
        )
        // Cards from this turn replace unsaved cards from an earlier one.
        val turnDrafts = mutableListOf<AssistantEntryDraft>()
        // A small model may send the same chart twice.
        val turnCharts = linkedSetOf<AssistantChart>()
        val started = System.currentTimeMillis()
        currentTurn = AssistantTurnTrace(
            id = UUID.randomUUID().toString(), startedAtMillis = started,
            promptVersion = AssistantPrompt.PROMPT_VERSION,
            modelId = _state.value.telemetry.modelId, backend = _state.value.telemetry.backend,
            contextTokens = ASSISTANT_CONTEXT_TOKENS, maxOutputTokens = ASSISTANT_REPLY_TOKENS, maxToolCalls = settings.maxToolCalls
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
            override fun onChart(chart: AssistantChart) { turnCharts += chart }
        }, knownFacts = checkedReply.knownFacts(overview, financeState)) } catch (failure: Throwable) {
            finishTurn("error", emptyList(), started)
            throw failure
        }
        checkedReply.record(outcome, financeState)
        finishTurn(
            when (outcome) {
                is AssistantTurnOutcome.Answer -> "answer"
                is AssistantTurnOutcome.Clarification -> "clarification"
                AssistantTurnOutcome.ChartShown -> "chart"
                is AssistantTurnOutcome.Entries -> "entries"
            },
            (outcome as? AssistantTurnOutcome.Entries)?.drafts?.filter { it.setting == null }.orEmpty(), started
        )
        turnCharts.forEach { addAssistantMessage(it.title, authoritative = true, chart = it) }
        when (outcome) {
            is AssistantTurnOutcome.Answer -> addAssistantMessage(outcome.text, outcome.authoritative)
            is AssistantTurnOutcome.Clarification -> addAssistantMessage(outcome.text, false)
            AssistantTurnOutcome.ChartShown -> Unit
            is AssistantTurnOutcome.Entries -> {
                val cards = outcome.drafts.filter { it.setting == null }
                showCards(cards)
                outcome.drafts.mapNotNull { it.setting }.forEach { applySetting(it) }
                if (cards.isNotEmpty()) addAssistantMessage(entriesReadyMessage(cards, financeState), authoritative = false)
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

    private suspend fun addAssistantMessage(text: String, authoritative: Boolean, saved: SavedRecordRef? = null, undo: AssistantUndo? = null, id: String = UUID.randomUUID().toString(), chart: AssistantChart? = null) {
        val clean = text.trim().take(4_000)
        if (clean.isBlank()) return
        val message = AssistantUiMessage(id, AssistantMessageRole.ASSISTANT, clean, authoritative, saved, undo, chart)
        _state.value = _state.value.copy(messages = _state.value.messages + message)
        withContext(Dispatchers.IO) {
            store.saveMessage(message.id, _state.value.conversationId, "ASSISTANT", clean, if (authoritative) "AUTHORITATIVE" else "DELIVERED", null, System.currentTimeMillis(), saved?.encode(), undo?.encode(), chart?.encode())
        }
    }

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
