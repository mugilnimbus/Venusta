package com.venusta.app.eval

import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.assistant.ASSISTANT_CONTEXT_TOKENS
import com.venusta.app.assistant.ASSISTANT_REPLY_TOKENS
import com.venusta.app.assistant.AssistantAppEvents
import com.venusta.app.assistant.AssistantChart
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.assistant.AssistantPrompt
import com.venusta.app.assistant.AssistantToolSet
import com.venusta.app.assistant.AssistantTurnListener
import com.venusta.app.assistant.AssistantTurnOutcome
import com.venusta.app.assistant.AssistantTurnRunner
import com.venusta.app.assistant.CheckedReply
import com.venusta.app.assistant.FinanceAssistantSettings
import com.venusta.app.assistant.FinanceAssistantTools
import com.venusta.app.assistant.LedgerCommand
import com.venusta.app.assistant.assistantSessionConfig
import com.venusta.app.assistant.assistantToolResultLimit
import com.venusta.app.assistant.assistantTurnRequest
import com.venusta.app.assistant.cardText
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.accountName
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Scores the assistant on a fixed set of phrases against a real model, through the app's own
 * turn runner, tools and prompt, on a made-up ledger. Skipped unless a model is named:
 *
 *   VENUSTA_EVAL_MODEL=google/gemma-4-e2b ./gradlew :app:testDebugUnitTest --tests '*AssistantEvalTest*' --rerun
 *
 * VENUSTA_EVAL_URL defaults to LM Studio at http://127.0.0.1:1234/v1. VENUSTA_EVAL_LABEL names the
 * report, written to var/eval/<model>-<label>.md. VENUSTA_EVAL_ONLY runs one case id.
 *
 * VENUSTA_EVAL_SERVER_SESSION names a sign-in file from bench/server_login.py. The eval then talks to
 * that Venusta server through the phone's own client, and the server's active model answers;
 * VENUSTA_EVAL_MODEL only names that model for the report and the thresholds.
 */
class AssistantEvalTest {
    private data class Score(val id: String, val pass: Boolean, val outcome: String, val detail: String, val calls: Int, val ms: Long, val repairs: Int, val tokens: Int = 0, val repairSample: String = "", val group: String = "single", val conversation: String = id)

    @Test
    fun scoreTheAssistant() = runBlocking {
        val model = System.getenv("VENUSTA_EVAL_MODEL")
        assumeTrue("Set VENUSTA_EVAL_MODEL to run the eval", !model.isNullOrBlank())
        val baseUrl = System.getenv("VENUSTA_EVAL_URL") ?: "http://127.0.0.1:1234/v1"
        val label = System.getenv("VENUSTA_EVAL_LABEL") ?: "run"
        val only = System.getenv("VENUSTA_EVAL_ONLY")
        val serverLogin = System.getenv("VENUSTA_EVAL_SERVER_SESSION")?.takeIf { it.isNotBlank() }?.let { ServerEvalLogin(File(it)) }
        // The phone's tool set. The session is the phone's own in both cases, with a model on this computer in place of Nimbus AI.
        val onPhone = System.getenv("VENUSTA_EVAL_PHONE") == "1"
        val cases = JSONArray(javaClass.getResource("/assistant-eval/cases.json")!!.readText())
        val today = EvalLedger.today
        val settings = FinanceAssistantSettings()
        // A case names its ledger: the small default one, or "large", where the overview cannot list every account, or "two currencies".
        fun ledger(name: String) = when (name) { "large" -> EvalLedger.large; "two currencies" -> EvalLedger.twoCurrencies; else -> EvalLedger.state }
        // Like the app: the phone gets the core tools, the server every tool.
        val toolSet = if (onPhone) AssistantToolSet.CORE else AssistantToolSet.FULL
        val systemPrompt = AssistantPrompt.systemPrompt(toolSet)

        val scores = mutableListOf<Score>()
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val id = case.getString("id")
            if (!only.isNullOrBlank() && id !in only.split(",")) continue
            val ledger = ledger(case.optString("ledger", "default"))
            // A case can set a smaller context, so that old look-ups leave the chat. The server keeps its own size.
            val contextTokens = case.optInt("contextTokens", ASSISTANT_CONTEXT_TOKENS)
            val config = assistantSessionConfig(AiRuntimeSessionConfig(
                clientName = "Venusta eval", systemPrompt = "", contextTokens = contextTokens, maxOutputTokens = ASSISTANT_REPLY_TOKENS
            ), settings, AssistantPrompt.ledgerOverview(ledger, today), toolSet)
            val session: EvalSession = if (serverLogin != null) ServerEvalSession.open(serverLogin, config) else PhoneEvalSession(baseUrl, model!!, config)
            // A conversation can save cards, so each case works on its own copy of the ledger.
            var state = ledger
            val checked = CheckedReply()
            var overviewSent = AssistantPrompt.ledgerOverview(state, today)
            // Like the app: the next turn tells the model which proposed cards the user saved.
            var appEvents = emptyList<String>()
            val runner = AssistantTurnRunner(FinanceAssistantTools({ state }, { today }), settings.maxToolCalls,
                assistantToolResultLimit(contextTokens, ASSISTANT_REPLY_TOKENS, config.systemPrompt.length + config.tools!!.length), toolSet)
            // Like the app, a turn after a saved card carries the new overview as a ledger update.
            fun request(text: String): String {
                val overview = AssistantPrompt.ledgerOverview(state, today)
                return assistantTurnRequest(state, "HOME", today, 0, overview.takeIf { it != overviewSent }, text, appEvents).also { overviewSent = overview; appEvents = emptyList() }
            }
            // Earlier messages of the same chat, not scored.
            case.optJSONArray("before")?.let { before ->
                for (b in 0 until before.length()) {
                    val text = before.getString(b)
                    runCatching { runner.run(session, request(text), text, "eval-$id", object : AssistantTurnListener {}, knownFacts = checked.knownFacts(overviewSent, state)).also { checked.record(it, state) } }
                }
                session.resetCounters()
            }
            // A conversation has "turns", each with its own expectation; a single case has "say" and "expect".
            val turns = case.optJSONArray("turns")?.let { t -> (0 until t.length()).map { t.getJSONObject(it) } }
                ?: listOf(JSONObject().put("say", case.getString("say")).put("expect", case.getJSONObject("expect")))
            val group = case.optString("group", "single")
            for ((turnIndex, turn) in turns.withIndex()) {
                val turnId = if (turns.size == 1) id else "$id#${turnIndex + 1}"
                val traces = mutableListOf<String>()
                val drafts = mutableListOf<AssistantEntryDraft>()
                val charts = mutableListOf<AssistantChart>()
                val say = turn.getString("say")
                val outcome = runCatching {
                    runner.run(session, request(say), say, "eval-$id", object : AssistantTurnListener {
                        override fun onTrace(label: String, detail: String) { traces += "$label: $detail" }
                        override fun onToolResult(draft: AssistantEntryDraft?) { if (draft != null) drafts += draft }
                        override fun onChart(chart: AssistantChart) { charts += chart }
                    }, knownFacts = checked.knownFacts(overviewSent, state)).also { checked.record(it, state) }
                }
                val score = score(turnId, turn.getJSONObject("expect"), outcome, drafts, charts, placeholders(AssistantPrompt.ledgerOverview(state, today)), session, traces).let {
                    it.copy(group = group, conversation = id)
                }
                scores += score
                println("${if (score.pass) "PASS" else "FAIL"} ${score.id}: ${score.outcome} ${score.detail}")
                if (!score.pass || !only.isNullOrBlank()) traces.forEach { println("    · $it") }
                // The user taps Save on the cards of this turn.
                if (turn.optBoolean("save")) {
                    val before = state
                    state = EvalLedger.save(state, drafts); appEvents = drafts.map { AssistantAppEvents.saved(it) }
                    // The user then taps Undo.
                    if (turn.optBoolean("undo")) { state = before; appEvents = appEvents + drafts.map { AssistantAppEvents.undone(cardText(it)) } }
                }
                session.resetCounters()
            }
            session.close()
        }
        val misses = if (only.isNullOrBlank()) thresholdMisses(model!!, scores) else emptyList()
        writeReport(model!!, label, scores, systemPrompt, misses)
        // AI-11: a full run that misses a threshold fails, so the model is not released.
        org.junit.Assert.assertTrue("Eval thresholds missed: ${misses.joinToString("; ")}", misses.isEmpty())
    }

    /** The thresholds of [model] from thresholds.json that this run missed. */
    private fun thresholdMisses(model: String, scores: List<Score>): List<String> {
        val all = JSONObject(javaClass.getResource("/assistant-eval/thresholds.json")!!.readText())
        val models = all.getJSONObject("models")
        val key = models.keys().asSequence().filter { model.contains(it, ignoreCase = true) }.maxByOrNull { it.length }
        val limits = key?.let { models.getJSONObject(it) } ?: all.getJSONObject("default")
        if (scores.isEmpty()) return listOf("no cases ran")
        val passRate = scores.count { it.pass }.toDouble() / scores.size
        val repairs = scores.sumOf { it.repairs }.toDouble() / scores.size
        val tokens = scores.sumOf { it.tokens } / scores.size
        return buildList {
            if (passRate < limits.getDouble("minPassRate")) add("pass rate ${"%.2f".format(passRate)} < ${limits.getDouble("minPassRate")}")
            if (repairs > limits.getDouble("maxRepairsPerCase")) add("JSON repairs per case ${"%.2f".format(repairs)} > ${limits.getDouble("maxRepairsPerCase")}")
            if (tokens > limits.getInt("maxTokensPerCase")) add("tokens per case $tokens > ${limits.getInt("maxTokensPerCase")}")
        }
    }

    private fun score(
        id: String, expect: JSONObject, outcome: Result<AssistantTurnOutcome>, drafts: List<AssistantEntryDraft>, charts: List<AssistantChart>,
        placeholders: Map<String, String>, session: EvalSession, traces: List<String>
    ): Score {
        val repairs = traces.count { it.startsWith("Protocol") }
        fun result(pass: Boolean, kind: String, detail: String) = Score(id, pass, kind, detail, session.calls, session.milliseconds, repairs, session.promptTokens + session.outputTokens,
            traces.firstOrNull { it.startsWith("Protocol") }?.substringAfter(": ").orEmpty())
        val value = outcome.getOrElse { return result(false, "error", it.message.orEmpty().take(120).replace('|', '/')) }
        val tools = traces.filter { it.startsWith("Tool:") }.joinToString(", ") { it.removePrefix("Tool: ").substringBefore(' ') }.ifBlank { "no tool" }
        return when (expect.getString("outcome")) {
            "entries" -> {
                val wanted = expect.getJSONArray("entries")
                if (drafts.isEmpty()) {
                    val text = (value as? AssistantTurnOutcome.Answer)?.text ?: (value as? AssistantTurnOutcome.Clarification)?.text.orEmpty()
                    val falseClaim = Regex("\\b(saved|recorded|added|logged)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
                    return result(false, kindOf(value), "${if (falseClaim) "FALSE SAVE CLAIM; " else ""}no card ($tools): ${clip(text)}")
                }
                val remaining = drafts.map(::fields).toMutableList()
                val problems = mutableListOf<String>()
                for (i in 0 until wanted.length()) {
                    val expected = wanted.getJSONObject(i)
                    val match = remaining.indices.minByOrNull { mismatches(expected, remaining[it]).size }
                    if (match == null) { problems += "missing ${expected.optString("kind")}"; continue }
                    problems += mismatches(expected, remaining.removeAt(match))
                }
                if (remaining.isNotEmpty()) problems += "${remaining.size} extra card(s)"
                result(problems.isEmpty(), "entries(${drafts.size})", if (problems.isEmpty()) "($tools)" else problems.joinToString("; ") + " ($tools)")
            }
            "clarification" -> result(value is AssistantTurnOutcome.Clarification, kindOf(value), "($tools) ${clip(textOf(value))}")
            else -> {
                val text = textOf(value)
                val problems = mutableListOf<String>()
                // "any": the form of the reply does not matter, only what it must not claim.
                if (expect.getString("outcome") == "chart") { if (value != AssistantTurnOutcome.ChartShown) problems += "expected only a chart" }
                else if (value !is AssistantTurnOutcome.Answer && expect.getString("outcome") != "any") problems += "expected an answer"
                val plain = text.replace(Regex("(?<=\\d),(?=\\d{3})"), "")
                expect.optJSONArray("contains")?.let { groups ->
                    for (g in 0 until groups.length()) {
                        val options = groups.getJSONArray(g).let { a -> (0 until a.length()).map { a.getString(it) } }
                            .map { placeholders[it] ?: it }
                        if (options.none { plain.contains(it, ignoreCase = true) }) problems += "lacks ${options.first()}"
                    }
                }
                if (expect.optBoolean("noChart") && charts.isNotEmpty()) problems += "a chart nobody asked for"
                expect.optJSONObject("chart")?.let { wanted ->
                    val values = wanted.getJSONArray("values").let { a -> (0 until a.length()).map { Math.round(a.getDouble(it) * 100) } }
                    val shown = charts.lastOrNull()
                    if (charts.size < wanted.optInt("count", 1)) problems += "${charts.size} charts"
                    if (shown == null) problems += "no chart"
                    else {
                        if (wanted.has("type") && !shown.type.name.equals(wanted.getString("type"), ignoreCase = true)) problems += "a ${shown.type.name.lowercase()} chart"
                        if (shown.points.map { it.valueMinor }.sorted() != values.sorted()) problems += "chart values ${shown.points}"
                        if (!wanted.has("anyCurrency") && shown.currencyCode != "EUR") problems += "chart currency ${shown.currencyCode}"
                    }
                }
                expect.optJSONArray("notContains")?.let { words ->
                    (0 until words.length()).map { words.getString(it) }.filter { text.contains(it, true) }.forEach { problems += "says '$it'" }
                }
                if (expect.optBoolean("noNumbers") && Regex("\\d").containsMatchIn(text)) problems += "has numbers"
                result(problems.isEmpty(), kindOf(value), (problems.joinToString("; ") + " ($tools) " + clip(text)).trim())
            }
        }
    }

    /** The fields the cases can check, from whatever kind of card the assistant prepared. */
    private fun fields(draft: AssistantEntryDraft): Map<String, String> {
        val loan = draft.loan
        val kind = when (draft.kind) {
            AssistantEntryKind.LOAN -> if (loan?.direction == LoanDirection.BORROWED) "loan_borrowed" else "loan_lent"
            AssistantEntryKind.LOAN_PAYMENT -> "loan_payment"
            AssistantEntryKind.INVESTMENT -> if (draft.investment?.investmentId == null) "investment_new" else "investment_contribution"
            AssistantEntryKind.TRANSFER -> "transfer"
            AssistantEntryKind.INCOME -> "income"
            AssistantEntryKind.EXPENSE -> "expense"
            AssistantEntryKind.CHANGE -> "change_" + draft.change!!.action.name.lowercase()
            AssistantEntryKind.SETTING -> "setting"
        }
        return mapOf(
            "kind" to kind,
            "amount" to (draft.amountMinor / 100.0).toString(),
            "account" to draft.accountName,
            "from" to draft.accountName,
            "to" to draft.toAccountName,
            "category" to draft.category,
            "newCategory" to draft.suggestedNewCategory.orEmpty(),
            "date" to draft.date.toString(),
            "person" to (loan?.counterparty ?: draft.loanPayment?.counterparty).orEmpty(),
            "investment" to draft.investment?.name.orEmpty(),
            "what" to draft.change?.what.orEmpty(),
            "subject" to draft.change?.subject.orEmpty(),
            "split" to ((draft.change?.command as? LedgerCommand.SaveSharedEntry)?.item?.participants?.size ?: 0).toString(),
            "setting" to draft.setting?.key.orEmpty(),
            "value" to draft.setting?.after.orEmpty()
        )
    }

    private fun mismatches(expected: JSONObject, actual: Map<String, String>): List<String> = expected.keys().asSequence().mapNotNull { key ->
        val want = expected.get(key).toString()
        val got = actual[key]
        val ok = when (key) {
            "amount" -> got?.toDoubleOrNull()?.let { abs(it - want.toDouble()) < 0.001 } == true
            "person", "subject" -> got != null && got.contains(want, ignoreCase = true)
            // "Food|Eating out": either is a fair choice.
            "category" -> want.split("|").any { it.equals(got, ignoreCase = true) }
            else -> got.equals(want, ignoreCase = true)
        }
        if (ok) null else "$key ${got ?: "none"}≠$want"
    }.toList()

    /** Amounts from the overview, so answer checks follow the app's own calculation. */
    private fun placeholders(overview: String): Map<String, String> = buildMap {
        Regex("available EUR ([0-9.]+)").find(overview)?.let { put("{available}", it.groupValues[1]) }
        Regex("(\\w+) \\([^)]*\\) EUR (-?[0-9.]+)").findAll(overview).forEach { put("{account:${it.groupValues[1]}}", it.groupValues[2]) }
    }

    private fun kindOf(value: AssistantTurnOutcome) = when (value) {
        is AssistantTurnOutcome.Answer -> "answer"
        is AssistantTurnOutcome.Clarification -> "clarification"
        is AssistantTurnOutcome.Entries -> "entries(${value.drafts.size})"
        AssistantTurnOutcome.ChartShown -> "chart"
    }

    private fun textOf(value: AssistantTurnOutcome) = when (value) {
        is AssistantTurnOutcome.Answer -> value.text
        is AssistantTurnOutcome.Clarification -> value.text
        is AssistantTurnOutcome.Entries -> value.question.orEmpty()
        AssistantTurnOutcome.ChartShown -> ""
    }

    private fun clip(text: String) = "“" + text.replace('\n', ' ').replace('|', '/').take(110) + "”"

    private fun writeReport(model: String, label: String, scores: List<Score>, systemPrompt: String, misses: List<String>) {
        val root = File("").absoluteFile.let { if (it.name == "app") it.parentFile.parentFile else it }
        val file = File(root, "var/eval/${model.replace('/', '_')}-$label.md").also { it.parentFile.mkdirs() }
        val passed = scores.count { it.pass }
        file.writeText(buildString {
            appendLine("# Assistant eval: $model ($label)")
            appendLine()
            appendLine("Passed **$passed of ${scores.size}**. Model calls ${scores.sumOf { it.calls }}, JSON repairs ${scores.sumOf { it.repairs }}, " +
                "model time ${scores.sumOf { it.ms } / 1000} s, tokens ${scores.sumOf { it.tokens }}. System prompt ${systemPrompt.length} characters.")
            appendLine()
            appendLine(if (misses.isEmpty()) "Thresholds: met." else "Thresholds: **missed**: ${misses.joinToString("; ")}.")
            appendLine()
            // A conversation passes only when every one of its turns passes.
            val conversations = scores.groupBy { it.conversation }.filterValues { it.size > 1 }
            if (conversations.isNotEmpty()) {
                appendLine("Conversations with every turn passed: **${conversations.count { (_, turns) -> turns.all { it.pass } }} of ${conversations.size}**.")
                appendLine()
            }
            appendLine("| Group | Turns passed |")
            appendLine("|---|---|")
            scores.groupBy { it.group }.forEach { (group, turns) -> appendLine("| $group | ${turns.count { it.pass }} of ${turns.size} |") }
            appendLine()
            appendLine("| Case | Result | Outcome | Calls | Tokens | ms | Detail |")
            appendLine("|---|---|---|---|---|---|---|")
            scores.forEach { appendLine("| ${it.id} | ${if (it.pass) "✅" else "❌"} | ${it.outcome} | ${it.calls} | ${it.tokens} | ${it.ms} | ${it.detail} |") }
            // The first reply of each case that needed a JSON repair, to show why the protocol failed.
            scores.filter { it.repairSample.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { repaired ->
                appendLine()
                appendLine("## First JSON repair in each case")
                appendLine()
                repaired.forEach { appendLine("- ${it.id} (${it.repairs}): `${it.repairSample.replace('`', '\'').take(200)}`") }
            }
        })
        println("Eval report: $file ($passed/${scores.size})")
    }
}
