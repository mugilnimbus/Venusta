package com.venusta.app

import com.venusta.app.data.FinanceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

/** How one user turn ended. */
sealed interface AssistantTurnOutcome {
    /** A plain answer. [authoritative] means every number came from a Finance tool result. */
    data class Answer(val text: String, val authoritative: Boolean) : AssistantTurnOutcome
    data class Clarification(val text: String) : AssistantTurnOutcome
    /**
     * Unsaved entries for the user to check, one card each. [question] is the model's follow-up when it
     * prepared some entries and needs a detail for another.
     */
    data class Entries(val drafts: List<AssistantEntryDraft>, val question: String? = null) : AssistantTurnOutcome
}

/** What the app shows while a turn runs. Every call is optional. */
interface AssistantTurnListener {
    fun onDelta(text: String) {}
    fun onUsage(usage: AiInferenceUsage) {}
    fun onTrace(label: String, detail: String) {}
    fun onToolCall(name: String, arguments: JSONObject) {}
    fun onToolResult(draft: AssistantEntryDraft?) {}
    /** A tool call ended: its result size and status, for the turn trace (AI-03). */
    fun onToolDone(name: String, arguments: JSONObject, resultCharacters: Int, status: String) {}
}

/** The first message of a turn: app facts, the ledger overview when it changed, and the user's words. */
fun assistantTurnRequest(
    state: FinanceState,
    screen: String,
    today: LocalDate,
    pendingSyncCount: Int,
    ledgerUpdate: String?,
    userText: String,
    unsavedCards: List<AssistantEntryDraft> = emptyList()
): String = JSONObject()
    .put("session_context", JSONObject(FinanceAssistantTools.contextJson(state, screen, today, pendingSyncCount)))
    .apply { if (ledgerUpdate != null) put("ledger_update", ledgerUpdate) }
    // Cards shown but not saved are not in the ledger. Without this the model takes "make it 15"
    // as an edit of a saved entry, searches for it, and never finds it.
    .apply { if (unsavedCards.isNotEmpty()) put("unsaved_cards", org.json.JSONArray(unsavedCards.map(::unsavedCardText))) }
    .put("user_message", userText)
    .toString()

/** One unsaved card in a line the model can copy values from: "expense 12.00 Food, account Cash, 2026-12-15, note Lunch". */
internal fun unsavedCardText(draft: AssistantEntryDraft): String {
    val kind = when (draft.kind) {
        AssistantEntryKind.LOAN -> "loan " + draft.loan?.direction?.name?.lowercase().orEmpty()
        AssistantEntryKind.LOAN_PAYMENT -> "loan payment"
        AssistantEntryKind.CHANGE -> draft.change?.let { "${it.action.name.lowercase()} ${it.what} ${it.subject}" } ?: "change"
        else -> draft.kind.name.lowercase()
    }
    return buildList {
        add("$kind ${"%.2f".format(java.util.Locale.ROOT, draft.amountMinor / 100.0)} ${draft.category}".trim())
        if (draft.accountName.isNotBlank()) add(if (draft.kind == AssistantEntryKind.TRANSFER) "from ${draft.accountName}" else "account ${draft.accountName}")
        if (draft.toAccountName.isNotBlank()) add("to ${draft.toAccountName}")
        (draft.loan?.counterparty ?: draft.loanPayment?.counterparty)?.let { add("person $it") }
        draft.investment?.name?.let { add("investment $it") }
        add(draft.date.toString())
        if (draft.note.isNotBlank()) add("note ${draft.note.take(60)}")
    }.joinToString(", ")
}

/** The session's system prompt: the tool contract, the response style and the ledger overview. */
fun assistantSystemPrompt(settings: FinanceAssistantSettings, overview: String?): String =
    settings.systemPrompt + "\nResponse style: " + settings.responseStyle.instruction +
        overview?.let { "\nLedger overview (background facts, not a request):\n$it" }.orEmpty()

/**
 * Runs one user turn against a model session: parses each reply, runs the Finance tools it asks for,
 * returns their results, and decides when the turn is over. The app and the on-device eval both use it,
 * so the eval measures exactly what ships.
 */
class AssistantTurnRunner(
    private val tools: FinanceAssistantTools,
    private val maxToolCalls: Int,
    private val toolResultLimit: Int
) {
    suspend fun run(
        session: AiInferenceSession,
        request: String,
        userText: String,
        conversationId: String,
        listener: AssistantTurnListener = object : AssistantTurnListener {}
    ): AssistantTurnOutcome {
        suspend fun send(message: String): String =
            session.sendUserMessageDetailed(message) { listener.onDelta(it) }.also { listener.onUsage(it.usage) }.text

        var raw = send(request)
        val unsavedCards = runCatching { JSONObject(request).optJSONArray("unsaved_cards") }.getOrNull()
        var usedFinanceData = false
        val toolResults = StringBuilder()
        var awaitingToolCorrection = false
        var auditedUngroundedFinal = false
        val drafts = mutableListOf<AssistantEntryDraft>()
        val preparedCalls = mutableSetOf<String>()
        fun entries(question: String? = null): AssistantTurnOutcome {
            listener.onTrace("Entry", "Prepared ${drafts.size} entr${if (drafts.size == 1) "y" else "ies"} for the user to confirm")
            return AssistantTurnOutcome.Entries(drafts.toList(), question)
        }
        repeat(maxToolCalls) {
            val parsed = runCatching { AssistantDirectiveParser.parse(raw) }
            if (parsed.isFailure) {
                listener.onTrace("Protocol", "The model response needed a bounded JSON repair: " + raw.replace('\n', ' ').take(160))
                raw = send(directiveRepairRequest(parsed.exceptionOrNull()))
                return@repeat
            }
            when (val directive = parsed.getOrThrow()) {
                is AssistantModelDirective.Clarification -> {
                    if (drafts.isNotEmpty()) return entries(directive.message)
                    if (!usedFinanceData && !auditedUngroundedFinal) {
                        // A named group, loan or account can usually be looked up instead of asked about.
                        auditedUngroundedFinal = true
                        listener.onTrace("Grounding", "Gemma asked a question before using a tool; checking once")
                        raw = send(ungroundedFinalAuditRequest(userText))
                        return@repeat
                    }
                    listener.onTrace("Clarification", "The model requested one missing detail")
                    return AssistantTurnOutcome.Clarification(directive.message)
                }
                is AssistantModelDirective.Final -> {
                    // The cards are the result. The model's words are not shown: they could claim a save.
                    if (drafts.isNotEmpty()) return entries()
                    if (awaitingToolCorrection) {
                        listener.onTrace("Correction", "Gemma tried to answer before correcting the failed tool call")
                        raw = send(
                            "{\"protocol_error\":\"The previous tool call failed.\",\"instruction\":\"Use the supplied mistake and correction, then send a corrected tool_call before answering.\"}"
                        )
                        return@repeat
                    }
                    // Every tool-free answer is checked once: the model may describe an entry it never prepared.
                    if (!usedFinanceData && !auditedUngroundedFinal) {
                        auditedUngroundedFinal = true
                        listener.onTrace("Grounding", "Gemma produced a tool-free final; checking it in the same retained session")
                        raw = send(ungroundedFinalAuditRequest(userText))
                        return@repeat
                    }
                    val grounded = usedFinanceData && numbersAreGrounded(directive.message, toolResults.toString())
                    listener.onTrace("Answer", when {
                        grounded -> "Answered from Finance tool results"
                        usedFinanceData -> "Answer contains numbers that are not in the Finance results"
                        else -> "Answered without a financial claim"
                    })
                    return AssistantTurnOutcome.Answer(directive.message, authoritative = grounded)
                }
                is AssistantModelDirective.ToolCall -> {
                    // A small model may repeat the add call it just made instead of finishing.
                    if (drafts.isNotEmpty() && !preparedCalls.add(directive.name + directive.arguments)) return entries()
                    listener.onTrace("Tool", "${directive.name} ${directive.arguments.toString().take(200)}")
                    listener.onToolCall(directive.name, directive.arguments)
                    val result = withContext(Dispatchers.IO) { tools.execute(conversationId, directive.name, directive.arguments) }
                    val delivered = withUnsavedCardHint(directive.name, compactAssistantToolResult(result.resultJson, toolResultLimit), unsavedCards)
                    val status = runCatching { JSONObject(delivered).optString("status") }.getOrDefault("ERROR")
                    val draft = result.draft?.takeIf { status == "OK" }
                    listener.onToolDone(directive.name, directive.arguments, delivered.length, status)
                    listener.onToolResult(draft)
                    if (draft != null) {
                        drafts += draft
                        preparedCalls += directive.name + directive.arguments
                        if (drafts.size >= MAX_ENTRIES_PER_TURN) return entries()
                    }
                    if (status == "OK") {
                        usedFinanceData = true
                        toolResults.append(delivered)
                        awaitingToolCorrection = false
                        listener.onTrace("Venusta", if (draft != null) "Prepared an unsaved entry" else "Returned validated read-only data to Gemma")
                    } else {
                        val retryable = runCatching { JSONObject(delivered).optBoolean("retryable", false) }.getOrDefault(false)
                        awaitingToolCorrection = retryable
                        val problem = runCatching { JSONObject(delivered).getJSONObject("error").getString("mistake") }
                            .getOrDefault("Tool arguments did not match the contract")
                        listener.onTrace(if (retryable) "Correction" else "Venusta", if (retryable) "$problem Gemma can retry in this session" else problem)
                    }
                    raw = session.sendToolResultDetailed(directive.id, delivered) { listener.onDelta(it) }
                        .also { listener.onUsage(it.usage) }.text
                }
            }
        }
        if (drafts.isNotEmpty()) return entries()
        error("The assistant exceeded the safe tool-call limit")
    }

    companion object {
        /**
         * A search of the ledger cannot find a card that is not saved yet. When it finds nothing while cards
         * wait, the result says so, so the model corrects the card instead of asking the user to start again.
         */
        internal fun withUnsavedCardHint(tool: String, delivered: String, unsavedCards: org.json.JSONArray?): String {
            if (unsavedCards == null || unsavedCards.length() == 0) return delivered
            val json = runCatching { JSONObject(delivered) }.getOrNull() ?: return delivered
            val emptySearch = tool == "find_activity" && json.optString("status") == "OK" &&
                json.optJSONObject("data")?.optInt("recordCount", -1) == 0
            val missingRef = tool in setOf("edit_entry", "delete_entry") &&
                json.optJSONObject("error")?.optString("code") in setOf("NOT_FOUND", "MISSING_ARGUMENT")
            if (!emptySearch && !missingRef) return delivered
            return json.put(
                "unsaved_cards_note",
                "No saved entry matches. The user likely means an unsaved card: " +
                    (0 until unsavedCards.length()).joinToString("; ") { unsavedCards.optString(it) } +
                    ". To change a card, call its add tool again with every value and the change."
            ).toString()
        }


        /** Cards one message can prepare; more is almost certainly a loop. */
        private const val MAX_ENTRIES_PER_TURN = 8
    }
}
