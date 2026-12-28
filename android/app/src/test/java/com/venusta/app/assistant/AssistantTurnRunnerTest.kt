package com.venusta.app.assistant

import android.net.Uri
import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.ai.nativeTextDirective
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One message of the user, from the model's replies to what the chat shows. The model is scripted; the tools are real. */
class AssistantTurnRunnerTest {
    /** Gives the replies in order, and keeps what the app sent. */
    private class Model(vararg replies: AiInferenceResponse) : AiInferenceSession {
        constructor(vararg replies: String) : this(*replies.map { reply(it) }.toTypedArray())
        private val replies = ArrayDeque(replies.toList())
        val sent = mutableListOf<String>()
        val answeredCalls = mutableListOf<String>()
        val kept = mutableListOf<String>()
        override val sessionId = "test"
        private fun next(input: String): AiInferenceResponse { sent += input; return replies.removeFirst() }
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next(prompt)
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next(resultJson)
        override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit): AiInferenceResponse {
            answeredCalls += results.map { it.first }
            return next(results.joinToString { it.second })
        }
        override fun keepToolResults(results: List<Pair<String, String>>) { kept += results.map { it.second } }
        override suspend fun close() = Unit
    }

    private val charts = mutableListOf<AssistantChart>()
    private fun run(model: Model, text: String, facts: String = ""): AssistantTurnOutcome = runBlocking {
        AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 20_000, AssistantToolSet.CORE)
            .run(model, text, text, "c", object : AssistantTurnListener {
                override fun onChart(chart: AssistantChart) { charts += chart }
            }, facts)
    }
    private fun answer(model: Model, text: String = "How much did I spend this month", facts: String = "") = run(model, text, facts) as AssistantTurnOutcome.Answer
    private fun entries(model: Model, text: String) = run(model, text) as AssistantTurnOutcome.Entries

    // ---------- entries become cards ----------

    @Test fun `each entry gets its own card and the model's words are not shown`() {
        val outcome = entries(Model(expense("1", "3.5"), expense("2", "6"), final("Both saved!")), "Coffee 3.50 and a sandwich 6")
        assertEquals(listOf(350L, 600L), outcome.drafts.map { it.amountMinor })
        assertNull(outcome.question)
    }

    @Test fun `two entries in one reply become two cards`() {
        val model = Model(reply(expense("a", "8"), more = listOf(expense("b", "23.5"))), reply(final("Ready.")))
        assertEquals(listOf(800L, 2_350L), entries(model, "Spent 8 on coffee and 23.50 on groceries").drafts.map { it.amountMinor })
        assertEquals("every call gets its result", listOf("a", "b"), model.answeredCalls)
    }

    @Test fun `a repeated add call ends the turn without a second card`() {
        val transfer = call("add_transfer", """{"amount":200,"from":"Bank","to":"Savings"}""")
        val model = Model(transfer, transfer, transfer)
        assertEquals(1, entries(model, "Moved 200 to savings").drafts.size)
        assertEquals(2, model.sent.size)
    }

    @Test fun `an amount the user never gave is not put on a card`() {
        val question = """{"type":"clarification","message":"How much was it?"}"""
        assertTrue(run(Model(expense("1", "1"), question, question), "I spent money on coffee") is AssistantTurnOutcome.Clarification)
        assertEquals("an amount in words counts", 2_500L, entries(Model(expense("1", "25"), final("Ready")), "Dinner was twenty five euros").drafts.single().amountMinor)
    }

    // ---------- answers with money ----------

    @Test fun `an amount from memory is looked up before it is shown`() {
        val model = Model(final("You spent 60 EUR this month."), final("You spent 60 EUR this month."), lookUp, final("Here is what I found."))
        val answer = answer(model)
        assertEquals("Here is what I found.", answer.text)
        assertFalse("no number, so no mark that numbers were checked", answer.authoritative)
        assertTrue(model.sent[2], "find_activity" in model.sent[2])
    }

    @Test fun `an amount that is never looked up is not shown`() {
        val answer = answer(Model(final("You spent 60 EUR."), final("You spent 60 EUR."), final("It is 60 EUR.")))
        assertFalse(answer.text, "60" in answer.text)
        assertFalse(answer.authoritative)
    }

    @Test fun `an amount from the overview or the user passes, and so does an answer without money`() {
        assertEquals("You have €1,988.00.", answer(Model(final("You have €1,988.00."), final("You have €1,988.00.")), facts = "Bank: 1988.00 EUR").text)
        assertEquals("You had lunch on 25 December 2026.", answer(Model(final("x"), final("You had lunch on 25 December 2026."))).text)
        assertEquals("Yes, 12 EUR is a fair price.", answer(Model(final("x"), final("Yes, 12 EUR is a fair price.")), text = "Is 12 a fair price?").text)
    }

    @Test fun `a cut off answer says so and is not marked as checked`() {
        val answer = answer(Model(reply(lookUp), reply(final("You have 1 entry and"), cutOff = true)))
        assertEquals("You have 1 entry and$CUT_OFF_NOTE", answer.text)
        assertFalse(answer.authoritative)
    }

    /** Small models write a tool request in many ways. Whatever the app cannot use, the user must not see. */
    @Test fun `a tool request in any shape is never shown`() {
        val shapes = listOf(
            "```json\n$lookUp\n```", "Let me look that up.\n$lookUp", "$lookUp\nI will check.", "<tool_call>$lookUp</tool_call>",
            """{"tool_call":{"id":"1","name":"find_activity","arguments":{"period":"THIS_MONTH"}}}""",
            """{"type":"find_activity","arguments":{"period":"THIS_MONTH"}}""",
            lookUp.dropLast(20), "$lookUp\n$lookUp", "<think>I need the spending.</think>$lookUp", call("look_around", "{}")
        )
        for (shape in shapes) for (replies in listOf(listOf(shape) + List(7) { "Here is your spending." }, List(8) { shape })) {
            val shown = when (val outcome = runCatching { run(Model(*replies.map(::nativeTextDirective).toTypedArray()), "How much did I spend?") }.getOrNull()) {
                is AssistantTurnOutcome.Answer -> outcome.text
                is AssistantTurnOutcome.Clarification -> outcome.text
                else -> ""
            }
            assertFalse("$shape: the user would see $shown", listOf("\"type\"", "tool_call", "\"arguments\"", "```").any { it in shown })
        }
    }

    // ---------- charts ----------

    @Test fun `a chart ends the turn, and the model is not asked to describe it`() {
        val model = Model(spendingChart)
        assertEquals(AssistantTurnOutcome.ChartShown, run(model, "Chart my spending"))
        assertEquals(90_000L, charts.single().points.first().valueMinor)
        assertEquals("only the question was sent", listOf("Chart my spending"), model.sent)
        assertTrue("the chat keeps the chart for a follow-up", "Housing EUR 900.00" in model.kept.single())
    }

    @Test fun `own numbers of a chart must be in the user's message`() {
        run(Model(planChart), "Chart my plan: rent 900, fun 150")
        assertEquals(2, charts.single().points.size)
        val model = Model(planChart, spendingChart)
        run(model, "Chart my spending")
        assertEquals(listOf("Plan", "Spending"), charts.map { it.title })
        assertTrue(model.sent[1], "NUMBERS_NOT_GIVEN" in model.sent[1])
    }

    @Test fun `words about a chart that was refused are replaced`() {
        val model = Model(planChart, lookUp, final("Here is your chart."), final("Here is your chart."))
        assertEquals(AssistantTurnOutcome.Answer(NO_CHART_ANSWER, authoritative = false), run(model, "Chart my spending"))
        assertEquals(emptyList<AssistantChart>(), charts)
        assertEquals(missingChartRequest(), model.sent.last())
    }

    // ---------- the next message ----------

    @Test fun `saved and cancelled cards reach the next turn`() {
        val lunch = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 1_200, category = "Food",
            accountId = "cash", accountName = "Cash", date = LocalDate.of(2026, 12, 16), note = "Lunch"
        )
        fun events(vararg events: String) =
            JSONObject(assistantTurnRequest(EvalLedger.state, "HOME", EvalLedger.today, 0, null, "and coffee 3", events.toList())).optJSONArray("app_events")
        val sent = events(AssistantAppEvents.saved(lunch, "r1"), AssistantAppEvents.cancelled(lunch))!!
        assertTrue("It is in the ledger now as ref r1" in sent.getString(0))
        assertTrue("expense 12.00 Food, account Cash" in sent.getString(1))
        assertNull(events())
    }

    private companion object {
        fun reply(text: String, cutOff: Boolean = false, more: List<String> = emptyList()) =
            AiInferenceResponse(text, AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0), cutOff, moreToolCalls = more)
        fun call(name: String, arguments: String, id: String = "1") = """{"type":"tool_call","id":"$id","name":"$name","arguments":$arguments}"""
        fun expense(id: String, amount: String) = call("add_expense", """{"amount":$amount,"category":"Food","account":"Cash"}""", id)
        fun final(text: String) = nativeTextDirective(text)
        val lookUp = call("find_activity", """{"kind":"spending","period":"THIS_MONTH"}""")
        val spendingChart = call("show_chart", """{"type":"bar","title":"Spending","data":"spending","period":"THIS_MONTH"}""")
        val planChart = call("show_chart", """{"type":"bar","title":"Plan","data":"own_numbers","x":["Rent","Fun"],"y":[900,150]}""")
    }
}
