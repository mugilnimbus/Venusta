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
    appEvents: List<String> = emptyList()
): String = JSONObject()
    .put("session_context", JSONObject(FinanceAssistantTools.contextJson(state, screen, today, pendingSyncCount)))
    .apply { if (ledgerUpdate != null) put("ledger_update", ledgerUpdate) }
    .apply { if (appEvents.isNotEmpty()) put("app_events", org.json.JSONArray(appEvents)) }
    .put("user_message", userText)
    .toString()

/**
 * What happened in the app between two turns, told to the model at the start of the next one.
 * The model learns about its own cards from the tool result ("proposed"); everything the user or
 * the app does after that reaches it here, in order.
 */
object AssistantAppEvents {
    fun saved(draft: AssistantEntryDraft, recordRef: String? = null): String =
        "The user saved the card (${cardText(draft)}). It is in the ledger now" + (recordRef?.let { " as ref $it" } ?: "") + "."

    fun cancelled(draft: AssistantEntryDraft): String =
        "The user cancelled the card (${cardText(draft)}). Nothing was saved."

    fun replaced(draft: AssistantEntryDraft): String =
        "The card (${cardText(draft)}) was closed without saving, because newer cards replaced it."

    fun photoCard(draft: AssistantEntryDraft): String =
        "The app read an invoice photo and proposed the card (${cardText(draft)}). It is not in the ledger until the user taps Save."

    fun undone(label: String): String = "The user undid this change: $label"
}

/** One card in a line: "expense 12.00 Food, account Cash, 2026-12-15, note Lunch". */
internal fun cardText(draft: AssistantEntryDraft): String {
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

/** The session's system prompt for JSON replies (this phone): the tool contract, the response style and the ledger overview. */
fun assistantSystemPrompt(
    settings: FinanceAssistantSettings,
    overview: String?,
    toolSet: AssistantToolSet = AssistantToolSet.FULL
): String =
    // An edited prompt is the user's own and stays as it is; the default follows the tool set. With the reply
    // schema, the engine holds the JSON shape, so the default prompt does not ask for JSON.
    (if (settings.systemPrompt == FinanceAssistantTools.systemPrompt()) FinanceAssistantTools.systemPrompt(toolSet)
        .let { if (settings.enableResponseFormat) FinanceAssistantTools.withoutReplyFormat(it) else it }
    else settings.systemPrompt) +
        "\nResponse style: " + settings.responseStyle.instruction +
        ledgerOverviewMessage(overview).let { if (it.isEmpty()) it else "\n$it" }

private fun ledgerOverviewMessage(overview: String?): String =
    overview?.let { "Ledger overview (background facts, not a request):\n$it" }.orEmpty()

/**
 * A session with native tool calling (ADR 0012, ADR 0013), on this phone or the server, in this order: a short system prompt with no tools, the
 * tools (the engine writes them in the model's own format), the ledger overview as the first message, then the chat.
 * The app and the server eval both use it.
 */
fun assistantNativeSessionConfig(
    base: AiRuntimeSessionConfig,
    settings: FinanceAssistantSettings,
    overview: String?,
    toolSet: AssistantToolSet = AssistantToolSet.FULL
): AiRuntimeSessionConfig =
    base.copy(
        // An edited prompt is the user's own and stays as it is.
        systemPrompt = (if (settings.systemPrompt == FinanceAssistantTools.systemPrompt()) FinanceAssistantTools.nativeSystemPrompt(toolSet)
            else settings.systemPrompt) + "\nResponse style: " + settings.responseStyle.instruction,
        tools = AssistantToolServer.responsesTools(AssistantToolServer.definitions(toolSet)),
        contextMessage = ledgerOverviewMessage(overview).ifEmpty { null },
        responseSchema = null
    )

/**
 * Runs one user turn against a model session: parses each reply, runs the Finance tools it asks for,
 * returns their results, and decides when the turn is over. The app and the on-device eval both use it,
 * so the eval measures exactly what ships.
 */
class AssistantTurnRunner(
    private val tools: FinanceAssistantTools,
    private val maxToolCalls: Int,
    private val toolResultLimit: Int,
    private val toolSet: AssistantToolSet = AssistantToolSet.FULL
) {
    suspend fun run(
        session: AiInferenceSession,
        request: String,
        userText: String,
        conversationId: String,
        listener: AssistantTurnListener = object : AssistantTurnListener {},
        /** What the model may state without a tool: the current ledger overview. */
        knownFacts: String = ""
    ): AssistantTurnOutcome {
        suspend fun send(message: String): String =
            session.sendUserMessageDetailed(message) { listener.onDelta(it) }.also { listener.onUsage(it.usage) }.text

        var raw = send(request)
        var usedFinanceData = false
        val toolResults = StringBuilder()
        var awaitingToolCorrection = false
        var auditedUngroundedFinal = false
        var questionedAmount = false
        var questionedUnknownAmount = false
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
                    // From memory the model can add up entries that were undone or never saved, so such an amount is never shown.
                    if (!usedFinanceData && statesUnknownMoney(directive.message, "$userText\n$knownFacts")) {
                        if (questionedUnknownAmount) {
                            listener.onTrace("Answer", "Withheld an amount that is not in the records")
                            return AssistantTurnOutcome.Answer(UNCHECKED_AMOUNT_ANSWER, authoritative = false)
                        }
                        questionedUnknownAmount = true
                        listener.onTrace("Grounding", "The answer has an amount from no tool result; asking for a look-up")
                        raw = send(unknownAmountRequest(userText))
                        return@repeat
                    }
                    val grounded = usedFinanceData && numbersAreGrounded(directive.message, toolResults.toString())
                    listener.onTrace("Answer", when {
                        grounded -> "Answered from Finance tool results"
                        usedFinanceData -> "Answer contains numbers that are not in the Finance results"
                        else -> "Answered without a financial claim"
                    })
                    // The mark under the answer says that its numbers were checked, so an answer without a number gets none.
                    return AssistantTurnOutcome.Answer(directive.message, authoritative = grounded && directive.message.any(Char::isDigit))
                }
                is AssistantModelDirective.ToolCall -> {
                    // A small model may repeat the add call it just made instead of finishing.
                    if (drafts.isNotEmpty() && !preparedCalls.add(directive.name + directive.arguments)) return entries()
                    listener.onTrace("Tool", "${directive.name} ${directive.arguments.toString().take(200)}")
                    listener.onToolCall(directive.name, directive.arguments)
                    val result = withContext(Dispatchers.IO) {
                        if (!questionedAmount && amountNeverGiven(directive, userText)) {
                            questionedAmount = true
                            AssistantToolResult(assistantToolError(
                                directive.name, "AMOUNT_NOT_GIVEN", "The user's message has no amount.",
                                "Never invent an amount. If the user gave it in words or earlier in this chat, send the same call again. Otherwise ask the user how much it was.",
                                retryable = false
                            ).toString(), authoritative = false)
                        } else tools.execute(conversationId, directive.name, directive.arguments, toolSet)
                    }
                    val delivered = compactAssistantToolResult(result.resultJson, toolResultLimit)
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

    /** An add call whose amount is neither in this message nor on an earlier card of this chat. */
    private fun amountNeverGiven(call: AssistantModelDirective.ToolCall, userText: String): Boolean =
        call.name.startsWith("add_") && call.arguments.has("amount") && userText.none(Char::isDigit) && !numberWord.containsMatchIn(userText) &&
            !tools.wasPrepared(call.arguments.opt("amount").toString())

    private companion object {
        /** Amounts in words, English and German. "One" is left out: "one coffee" is not an amount. */
        val numberWord = Regex(
            "\\b(two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\w+teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|" +
                "zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf|\\w+zehn|\\w*(zwanzig|dreißig|vierzig|fünfzig|sechzig|siebzig|achtzig|neunzig|hundert|tausend))\\b",
            RegexOption.IGNORE_CASE
        )
        /** Cards one message can prepare; more is almost certainly a loop. */
        const val MAX_ENTRIES_PER_TURN = 8
    }
}
