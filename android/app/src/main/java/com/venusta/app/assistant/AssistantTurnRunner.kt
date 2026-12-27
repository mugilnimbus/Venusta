package com.venusta.app.assistant

import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.data.FinanceState
import com.venusta.app.data.accountName
import com.venusta.app.edits.saved
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** How one user turn ended. */
sealed interface AssistantTurnOutcome {
    /** A plain answer. [authoritative] means every number came from a Finance tool result. */
    data class Answer(val text: String, val authoritative: Boolean) : AssistantTurnOutcome
    data class Clarification(val text: String) : AssistantTurnOutcome
    /** The charts of [AssistantTurnListener.onChart] are the whole answer. */
    data object ChartShown : AssistantTurnOutcome
    /**
     * Unsaved entries for the user to check, one card each. [question] is the model's follow-up when it
     * prepared some entries and needs a detail for another.
     */
    data class Entries(val drafts: List<AssistantEntryDraft>, val question: String? = null) : AssistantTurnOutcome
}

/** Follows an answer that stopped at the reply limit. */
internal const val CUT_OFF_NOTE = "\n\n_This answer reached the length limit and is not complete. Ask me to continue, or ask for a shorter answer._"

/**
 * The last reply whose numbers were checked. While the records are the same, its amounts are still right, so a follow-up
 * such as "How much does it cost?" may repeat them.
 */
class CheckedReply {
    private var state: FinanceState? = null
    private var text = ""

    /** What the model may state without a look-up: the [overview], and the last checked reply if [current] is unchanged. */
    fun knownFacts(overview: String, current: FinanceState): String = if (state == current) "$overview\n$text" else overview

    fun record(outcome: AssistantTurnOutcome, current: FinanceState) {
        if (outcome is AssistantTurnOutcome.Answer && outcome.authoritative) { state = current; text = outcome.text }
    }

    fun clear() { state = null; text = "" }
}

/** What the app shows while a turn runs. Every call is optional. */
interface AssistantTurnListener {
    fun onDelta(text: String) {}
    fun onUsage(usage: AiInferenceUsage) {}
    fun onTrace(label: String, detail: String) {}
    fun onToolCall(name: String, arguments: JSONObject) {}
    fun onToolResult(draft: AssistantEntryDraft?) {}
    fun onChart(chart: AssistantChart) {}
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
    .put("session_context", JSONObject(AssistantPrompt.contextJson(state, screen, today, pendingSyncCount)))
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

internal fun ledgerOverviewMessage(overview: String?): String =
    overview?.let { "Ledger overview (background facts, not a request):\n$it" }.orEmpty()

/**
 * A session with native tool calling (ADR 0012, ADR 0013), on this phone or the server, in this order: a short system prompt with no tools, the
 * tools (the engine writes them in the model's own format), the ledger overview as the first message, then the chat.
 * The app and the server eval both use it.
 */
fun assistantSessionConfig(
    base: AiRuntimeSessionConfig,
    settings: FinanceAssistantSettings,
    overview: String?,
    toolSet: AssistantToolSet = AssistantToolSet.FULL
): AiRuntimeSessionConfig =
    base.copy(
        systemPrompt = AssistantPrompt.systemPrompt(toolSet) + "\nResponse style: " + settings.responseStyle.instruction,
        tools = AssistantToolDefinitions.responsesTools(AssistantToolDefinitions.definitions(toolSet)),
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
        var cutOff = false
        var moreCalls = emptyList<String>()
        fun read(reply: AiInferenceResponse): String {
            listener.onUsage(reply.usage)
            moreCalls = reply.moreToolCalls
            cutOff = reply.cutOff
            return reply.text
        }
        suspend fun send(message: String): String = read(session.sendUserMessageDetailed(message) { listener.onDelta(it) })
        fun shown(text: String): String = if (cutOff) "$text$CUT_OFF_NOTE" else text

        var raw = send(request)
        var usedFinanceData = false
        val toolResults = StringBuilder()
        var awaitingToolCorrection = false
        // Set once a reply without a look-up was checked. A reply to a greeting is not checked.
        var auditedUngroundedFinal = isGreeting(userText)
        var questionedAmount = false
        var questionedUnknownAmount = false
        // Set while a chart was refused and none was shown since.
        var chartMissing = false
        var questionedMissingChart = false
        val drafts = mutableListOf<AssistantEntryDraft>()
        /** The result of each call since the first card, by name and arguments. */
        val preparedCalls = mutableMapOf<String, String>()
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
                        raw = send(ungroundedQuestionAuditRequest())
                        return@repeat
                    }
                    listener.onTrace("Clarification", "The model requested one missing detail")
                    return AssistantTurnOutcome.Clarification(shown(directive.message))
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
                    // The model says "here is your chart" also when the chart was refused.
                    if (chartMissing) {
                        if (questionedMissingChart) return AssistantTurnOutcome.Answer(NO_CHART_ANSWER, authoritative = false)
                        questionedMissingChart = true
                        listener.onTrace("Correction", "The model ended the turn without the chart")
                        raw = send(missingChartRequest())
                        return@repeat
                    }
                    // A tool-free answer is checked once: the model may describe an entry it never prepared. An answer whose
                    // amounts are all in the known facts needs no check, and a second try can only make it worse.
                    if (!usedFinanceData && !auditedUngroundedFinal && !answersFromKnownFacts(directive.message, userText, knownFacts)) {
                        auditedUngroundedFinal = true
                        listener.onTrace("Grounding", "Gemma produced a tool-free final; checking it in the same retained session")
                        raw = send(ungroundedFinalAuditRequest())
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
                        raw = send(unknownAmountRequest())
                        return@repeat
                    }
                    val grounded = usedFinanceData && numbersAreGrounded(directive.message, toolResults.toString())
                    listener.onTrace("Answer", when {
                        cutOff -> "The answer stopped at the reply limit"
                        grounded -> "Answered from Finance tool results"
                        usedFinanceData -> "Answer contains numbers that are not in the Finance results"
                        else -> "Answered without a financial claim"
                    })
                    // The mark under the answer says that its numbers were checked, so an answer without a number gets none,
                    // and neither does one that was cut off, because its last number may be incomplete.
                    return AssistantTurnOutcome.Answer(shown(directive.message), authoritative = grounded && !cutOff && directive.message.any(Char::isDigit))
                }
                is AssistantModelDirective.ToolCall -> {
                    // One reply can hold several calls, such as two expenses in one message. Each one runs, and the model
                    // gets every result, so none is lost.
                    val calls = listOf(directive) + moreCalls.mapNotNull { runCatching { AssistantDirectiveParser.parse(it) }.getOrNull() as? AssistantModelDirective.ToolCall }
                    // A small model may repeat the add call it just made instead of finishing.
                    if (drafts.isNotEmpty() && calls.all { (it.name + it.arguments) in preparedCalls }) return entries()
                    awaitingToolCorrection = false
                    var chartsShown = 0
                    val results = calls.map { call ->
                        // The same call twice is a repeat, not a second entry.
                        preparedCalls[call.name + call.arguments]?.let { return@map call.id to it }
                        listener.onTrace("Tool", "${call.name} ${call.arguments.toString().take(200)}")
                        listener.onToolCall(call.name, call.arguments)
                        val result = withContext(Dispatchers.IO) {
                            if (!questionedAmount && amountNeverGiven(call, userText)) {
                                questionedAmount = true
                                AssistantToolResult(assistantToolError(
                                    call.name, "AMOUNT_NOT_GIVEN", "The user's message has no amount.",
                                    "Never invent an amount. If the user gave it in words or earlier in this chat, send the same call again. Otherwise ask the user how much it was.",
                                    retryable = false
                                ).toString(), authoritative = false)
                            } else if (call.name == "show_chart" && !ownNumbersWereGiven(call.arguments, userText)) AssistantToolResult(assistantToolError(
                                call.name, "NUMBERS_NOT_GIVEN", "The user's message does not have these numbers.",
                                "For the user's records, send data=${AssistantChartTool.DATA.dropLast(1).joinToString(" or ")} without y; Venusta fills in the values."
                            ).toString(), authoritative = false)
                            else tools.execute(call.name, call.arguments, toolSet)
                        }
                        val delivered = compactAssistantToolResult(result.resultJson, toolResultLimit / calls.size)
                        val status = runCatching { JSONObject(delivered).optString("status") }.getOrDefault("ERROR")
                        val draft = result.draft?.takeIf { status == "OK" }
                        listener.onToolDone(call.name, call.arguments, delivered.length, status)
                        listener.onToolResult(draft)
                        if (call.name == "show_chart") chartMissing = result.charts.isEmpty() && JSONObject(delivered).optBoolean("retryable")
                        if (result.charts.isNotEmpty()) chartsShown++
                        result.charts.forEach(listener::onChart)
                        if (draft != null) {
                            drafts += draft
                            if (drafts.size >= MAX_ENTRIES_PER_TURN) return entries()
                        }
                        if (status == "OK") {
                            usedFinanceData = true
                            toolResults.append(delivered)
                            listener.onTrace("Venusta", if (draft != null) "Prepared an unsaved entry" else "Returned validated read-only data to Gemma")
                        } else {
                            val retryable = runCatching { JSONObject(delivered).optBoolean("retryable", false) }.getOrDefault(false)
                            if (retryable) awaitingToolCorrection = true
                            val problem = runCatching { JSONObject(delivered).getJSONObject("error").getString("mistake") }
                                .getOrDefault("Tool arguments did not match the contract")
                            listener.onTrace(if (retryable) "Correction" else "Venusta", if (retryable) "$problem Gemma can retry in this session" else problem)
                        }
                        if (drafts.isNotEmpty()) preparedCalls[call.name + call.arguments] = delivered
                        call.id to delivered
                    }
                    // A chart is the answer. The model could only announce it, so it is not asked for a reply.
                    if (chartsShown == calls.size && drafts.isEmpty()) {
                        session.keepToolResults(results)
                        listener.onTrace("Answer", "The chart is the answer")
                        return AssistantTurnOutcome.ChartShown
                    }
                    raw = read(session.sendToolResultsDetailed(results) { listener.onDelta(it) })
                }
            }
        }
        if (drafts.isNotEmpty()) return entries()
        error("The assistant exceeded the safe tool-call limit")
    }

    /** A message with a number may be an entry to record, so its reply is always checked. */
    private fun answersFromKnownFacts(reply: String, userText: String, knownFacts: String): Boolean =
        userText.none(Char::isDigit) && !numberWord.containsMatchIn(userText) && statesUnknownMoney(reply, "") && !statesUnknownMoney(reply, knownFacts)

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
