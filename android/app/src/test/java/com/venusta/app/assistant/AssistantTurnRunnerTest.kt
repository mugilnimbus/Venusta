package com.venusta.app.assistant

import android.net.Uri
import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.ai.nativeTextDirective
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTurnRunnerTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
    private fun run(name: String, args: String) = tools.execute(name, JSONObject(args))
    /** Replies with the given model outputs in order. */
    private class ScriptedSession(vararg replies: String) : AiInferenceSession {
        private val queue = ArrayDeque(replies.toList())
        var calls = 0
            private set
        override val sessionId = "scripted"
        private fun next(): AiInferenceResponse {
            calls++
            return AiInferenceResponse(queue.removeFirst(), AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0))
        }
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next()
        override fun keepToolResults(results: List<Pair<String, String>>) = Unit
        override suspend fun close() {}
    }
    private class ManyCallsSession(vararg replies: AiInferenceResponse) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        val results = mutableListOf<List<Pair<String, String>>>()
        override val sessionId = "test"
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = replies.removeFirst()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = error("not used")
        override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit): AiInferenceResponse {
            this.results += results
            return replies.removeFirst()
        }
        override fun keepToolResults(results: List<Pair<String, String>>) = Unit
        override suspend fun close() = Unit
    }
    private fun expense(id: String, amount: String, note: String) =
        """{"type":"tool_call","id":"$id","name":"add_expense","arguments":{"amount":$amount,"category":"Food","note":"$note"}}"""
    private fun callReply(text: String, vararg more: String) =
        AiInferenceResponse(text, AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0), moreToolCalls = more.toList())
    private fun cards(session: ManyCallsSession) = runBlocking {
        val text = "Spent 8 on coffee and 23.50 on groceries"
        (AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(session, text, text, "c") as AssistantTurnOutcome.Entries).drafts.map { it.amountMinor }
    }
    private class ReplySession(vararg replies: AiInferenceResponse) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        override val sessionId = "test"
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = replies.removeFirst()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = replies.removeFirst()
        override fun keepToolResults(results: List<Pair<String, String>>) = Unit
        override suspend fun close() = Unit
    }
    private fun textReply(text: String, cutOff: Boolean = false) =
        AiInferenceResponse(text, AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0), cutOff)
    private val lookUp = textReply("""{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}""")
    private fun answerTo(vararg replies: AiInferenceResponse) = runBlocking {
        AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(ReplySession(*replies), "What did I spend?", "What did I spend?", "c") as AssistantTurnOutcome.Answer
    }
    private val call = """{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}"""
    private val shapes = mapOf(
        "plain" to call,
        "in a code block" to "```json\n$call\n```",
        "in a code block without a language" to "```\n$call\n```",
        "after words" to "Let me look that up.\n$call",
        "before words" to "$call\nI will check.",
        "in tags" to "<tool_call>$call</tool_call>",
        "wrapped" to """{"tool_call":{"id":"1","name":"find_activity","arguments":{"period":"THIS_MONTH"}}}""",
        "with the tool as the type" to """{"type":"find_activity","arguments":{"period":"THIS_MONTH"}}""",
        "cut off" to call.dropLast(20),
        "twice" to "$call\n$call",
        "after thinking" to "<think>I need the spending.</think>$call",
        "an unknown tool" to """{"type":"tool_call","id":"1","name":"look_around","arguments":{}}"""
    )
    private class FallbackSession(replies: List<String>) : AiInferenceSession {
        private val replies = ArrayDeque(replies)
        override val sessionId = "test"
        private fun next() = AiInferenceResponse(nativeTextDirective(replies.removeFirstOrNull() ?: "Here is your spending."), AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0))
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next()
        override fun keepToolResults(results: List<Pair<String, String>>) = Unit
        override suspend fun close() = Unit
    }
    private fun shownText(vararg replies: String): String = runBlocking {
        val runner = AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
        when (val outcome = runCatching { runner.run(FallbackSession(replies.toList()), "{}", "How much did I spend?", "c") }.getOrNull()) {
            is AssistantTurnOutcome.Answer -> outcome.text
            is AssistantTurnOutcome.Clarification -> outcome.text
            else -> ""
        }
    }
    private fun assertWords(shape: String, text: String) =
        listOf("\"type\"", "tool_call", "\"arguments\"", "```").forEach { assertFalse("$shape: the user would see $text", it in text) }
    private class RecordingSession(vararg replies: String) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        val sent = mutableListOf<String>()
        val kept = mutableListOf<String>()
        override val sessionId = "test"
        private fun next(input: String): AiInferenceResponse { sent += input; return AiInferenceResponse(replies.removeFirst(), AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0)) }
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next(prompt)
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next(resultJson)
        override fun keepToolResults(results: List<Pair<String, String>>) { kept += results.map { it.second } }
        override suspend fun close() = Unit
    }
    private val question = "How much did I spend this month"
    private fun final(text: String) = nativeTextDirective(text)
    private fun checkedAnswer(session: RecordingSession, facts: String = "", text: String = question) = runBlocking {
        AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(session, text, text, "c", knownFacts = facts) as AssistantTurnOutcome.Answer
    }
    private val lunch = AssistantEntryDraft(
        source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 1_200, category = "Food",
        accountId = "cash", accountName = "Cash", date = java.time.LocalDate.of(2026, 12, 16), note = "Lunch"
    )

    @Test fun `the runner collects one card per entry and never shows the models words`() = runBlocking {
        val session = ScriptedSession(
            """{"type":"tool_call","id":"1","name":"add_expense","arguments":{"amount":3.5,"category":"Food","account":"Cash"}}""",
            """{"type":"tool_call","id":"2","name":"add_expense","arguments":{"amount":6,"category":"Food","account":"Cash"}}""",
            """{"type":"final","message":"Both saved!"}"""
        )
        val outcome = AssistantTurnRunner(tools, 6, 20_000).run(session, "{}", "Coffee 3.50 and a sandwich 6", "c") as AssistantTurnOutcome.Entries
        assertEquals(listOf(350L, 600L), outcome.drafts.map { it.amountMinor })
        assertNull(outcome.question)
    }

    @Test fun `a repeated add call ends the turn without a duplicate card`() = runBlocking {
        val call = """{"type":"tool_call","id":"1","name":"add_transfer","arguments":{"amount":200,"from":"Bank","to":"Savings"}}"""
        val session = ScriptedSession(call, call, call)
        val outcome = AssistantTurnRunner(tools, 6, 20_000).run(session, "{}", "Moved 200 to savings", "c") as AssistantTurnOutcome.Entries
        assertEquals(1, outcome.drafts.size)
        assertEquals(2, session.calls)
    }

    @Test fun `an amount the user never gave is not put on a card`() = runBlocking {
        val invented = """{"type":"tool_call","id":"1","name":"add_expense","arguments":{"amount":1,"category":"Food","account":"Cash"}}"""
        val asked = AssistantTurnRunner(tools, 6, 20_000).run(
            ScriptedSession(invented, """{"type":"clarification","message":"How much was it?"}""", """{"type":"clarification","message":"How much was it?"}"""),
            "{}", "I spent money on coffee", "c")
        assertTrue(asked is AssistantTurnOutcome.Clarification)
        // An amount in words is accepted at once.
        val words = """{"type":"tool_call","id":"1","name":"add_expense","arguments":{"amount":25,"category":"Food","account":"Cash"}}"""
        val entry = AssistantTurnRunner(tools, 6, 20_000).run(
            ScriptedSession(words, """{"type":"final","message":"Ready"}"""), "{}", "Dinner was twenty five euros", "c") as AssistantTurnOutcome.Entries
        assertEquals(2_500L, entry.drafts.single().amountMinor)
    }

    @Test fun `two expenses in one reply become two cards`() {
        val session = ManyCallsSession(callReply(expense("a", "8", "coffee"), expense("b", "23.5", "groceries")), callReply(nativeTextDirective("Ready.")))
        assertEquals(listOf(800L, 2_350L), cards(session))
        assertEquals("every call gets its result", listOf("a", "b"), session.results.single().map { it.first })
    }

    @Test fun `the same call twice is one card`() {
        val inOneReply = ManyCallsSession(callReply(expense("a", "8", "coffee"), expense("b", "8", "coffee")), callReply(nativeTextDirective("Ready.")))
        assertEquals(listOf(800L), cards(inOneReply))
        val withANewOne = ManyCallsSession(
            callReply(expense("a", "8", "coffee")), callReply(expense("b", "8", "coffee"), expense("c", "23.5", "groceries")), callReply(nativeTextDirective("Ready."))
        )
        assertEquals(listOf(800L, 2_350L), cards(withANewOne))
        assertEquals(listOf(800L), cards(ManyCallsSession(callReply(expense("a", "8", "coffee")), callReply(expense("b", "8", "coffee")))))
    }

    @Test fun `a cut off answer says so and is not marked as checked`() {
        val answer = answerTo(lookUp, textReply(nativeTextDirective("You have 1 entry and"), cutOff = true))
        assertEquals("You have 1 entry and$CUT_OFF_NOTE", answer.text)
        assertFalse(answer.authoritative)
    }

    @Test fun `only the last reply of a turn decides`() {
        val answer = answerTo(textReply(nativeTextDirective("Let me think about"), cutOff = true), textReply(nativeTextDirective("Hello.")))
        assertEquals("Hello.", answer.text)
    }

    @Test fun `a tool request in any shape is not shown`() = shapes.forEach { (shape, reply) -> assertWords(shape, shownText(reply)) }

    @Test fun `a model that repeats the request is not shown either`() = shapes.forEach { (shape, reply) -> assertWords(shape, shownText(*Array(8) { reply })) }

    @Test fun `an ordinary answer is shown as it is`() {
        listOf("You spent nothing {yet}.", "Use **Settings** to change it.", "- Food\n- Rent").forEach { answer ->
            assertTrue(answer, shownText(answer, answer) == answer)
        }
    }

    @Test fun `an amount from memory is looked up before it is shown`() {
        val session = RecordingSession(
            final("You spent 60 EUR this month."), final("You spent 60 EUR this month."),
            """{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}""", final("Here is what I found.")
        )
        val answer = checkedAnswer(session)
        assertEquals("Here is what I found.", answer.text)
        assertFalse("No number, so no mark that numbers were checked", answer.authoritative)
        assertTrue(session.sent[2], session.sent[2].contains("find_activity"))
    }

    @Test fun `an amount that is never looked up is not shown`() {
        val answer = checkedAnswer(RecordingSession(final("You spent 60 EUR."), final("You spent 60 EUR."), final("It is 60 EUR.")))
        assertFalse(answer.text, answer.text.contains("60"))
        assertFalse(answer.authoritative)
    }

    @Test fun `an amount from the overview or the user and an answer without money pass`() {
        assertEquals("You have €1,988.00.", checkedAnswer(RecordingSession(final("You have €1,988.00."), final("You have €1,988.00.")), facts = "Bank: 1988.00 EUR").text)
        assertEquals("You had lunch with Anna on 25 December 2026.", checkedAnswer(RecordingSession(final("x"), final("You had lunch with Anna on 25 December 2026."))).text)
        assertEquals("Yes, 12 EUR is a fair price.", checkedAnswer(RecordingSession(final("x"), final("Yes, 12 EUR is a fair price.")), text = "Is 12 a fair price?").text)
    }

    /** "How much does it cost?" after a checked reply once got an unrelated balance, because the right amount was refused. */
    @Test fun `a checked reply may be repeated until the records change`() {
        val checked = CheckedReply()
        val state = EvalLedger.state
        checked.record(AssistantTurnOutcome.Answer("Netflix costs 15.99 EUR.", authoritative = true), state)
        checked.record(AssistantTurnOutcome.Answer("Maybe 99 EUR.", authoritative = false), state)
        assertTrue(checked.knownFacts("overview", state).contains("15.99"))
        assertFalse(checked.knownFacts("overview", state).contains("99 EUR.".prependIndent("Maybe ")))
        assertEquals("overview", checked.knownFacts("overview", state.copy(transactions = state.transactions.drop(1))))
        assertEquals("It costs 15.99 EUR.", checkedAnswer(RecordingSession(final("x"), final("It costs 15.99 EUR.")), facts = checked.knownFacts("", state)).text)
    }

    /** A right balance once turned into "I don't have enough information", because the check asked again. */
    @Test fun `an answer from the known facts is not checked again`() {
        val balance = RecordingSession(final("Your bank balance is EUR 4374.01."))
        assertEquals("Your bank balance is EUR 4374.01.", checkedAnswer(balance, facts = "Bank EUR 4374.01", text = "What is my bank balance?").text)
        assertEquals(1, balance.sent.size)
        // The message may be an entry to record, and an amount can match a balance by chance.
        val entry = RecordingSession(final("Noted, EUR 8.00 for coffee."), final("Noted, EUR 8.00 for coffee."))
        checkedAnswer(entry, facts = "Cash EUR 8.00", text = "8 for coffee")
        assertEquals(2, entry.sent.size)
    }

    /** "Hi" once cost two replies, and stood in the chat twice, because "How can I help you?" counted as a question to check. */
    @Test fun `a greeting is not checked and a check does not repeat the users words`() {
        for (text in listOf("Hi", "hello there!", "Good morning, ", "Thanks a lot.")) {
            val session = RecordingSession("""{"type":"clarification","message":"How can I help you?"}""")
            val outcome = runBlocking {
                AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE).run(session, text, text, "c")
            }
            assertEquals("How can I help you?", (outcome as AssistantTurnOutcome.Clarification).text)
            assertEquals(listOf(text), session.sent)
        }
        for (text in listOf("OK", "Yes", "Hi, how much do I have?", "Thanks, and last month?", question)) assertFalse(text, isGreeting(text))
        val checked = RecordingSession(final("You spent 60 EUR."), final("You spent 60 EUR."), final("It is 60 EUR."))
        checkedAnswer(checked)
        assertEquals(3, checked.sent.size)
        assertEquals(listOf(question), checked.sent.filter { question in it })
    }

    @Test fun `saved and cancelled cards reach the next turn`() {
        val events = listOf(AssistantAppEvents.saved(lunch, "r1"), AssistantAppEvents.cancelled(lunch))
        val request = JSONObject(assistantTurnRequest(EvalLedger.state, "HOME", EvalLedger.today, 0, null, "and coffee 3", events))
        val sent = request.getJSONArray("app_events")
        assertEquals(2, sent.length())
        assertTrue(sent.getString(0).contains("It is in the ledger now as ref r1"))
        assertTrue(sent.getString(1).contains("expense 12.00 Food, account Cash"))
        assertFalse(JSONObject(assistantTurnRequest(EvalLedger.state, "HOME", EvalLedger.today, 0, null, "hi")).has("app_events"))
    }

    @Test fun `photo cards and undo are events`() {
        assertTrue(AssistantAppEvents.photoCard(lunch).contains("invoice photo"))
        assertTrue(AssistantAppEvents.replaced(lunch).contains("without saving"))
        assertTrue(AssistantAppEvents.undone("Saved lunch").endsWith("Saved lunch"))
    }

    private fun chartCall(arguments: String) = """{"type":"tool_call","id":"1","name":"show_chart","arguments":$arguments}"""
    private val spendingChart = chartCall("""{"type":"bar","title":"Spending","data":"spending","period":"THIS_MONTH"}""")
    private val planChart = chartCall("""{"type":"bar","title":"Plan","data":"own_numbers","x":["Rent","Fun"],"y":[900,150]}""")
    private fun chartTurn(session: RecordingSession, text: String): Pair<List<AssistantChart>, AssistantTurnOutcome> = runBlocking {
        val charts = mutableListOf<AssistantChart>()
        val outcome = AssistantTurnRunner(tools, 6, 20_000, AssistantToolSet.CORE).run(session, "{}", text, "c", object : AssistantTurnListener {
            override fun onChart(chart: AssistantChart) { charts += chart }
        })
        charts to outcome
    }

    @Test fun `a chart ends the turn, and the model is not asked to describe it`() {
        val session = RecordingSession(spendingChart)
        val (charts, outcome) = chartTurn(session, "Chart my spending")
        assertEquals(90_000L, charts.single().points.first().valueMinor)
        assertEquals(AssistantTurnOutcome.ChartShown, outcome)
        assertEquals("only the question was sent", listOf("{}"), session.sent)
        assertTrue("the chat keeps the chart for a follow-up", "Housing EUR 900.00" in session.kept.single())
    }

    @Test fun `own numbers must be in the users message`() {
        assertEquals(2, chartTurn(RecordingSession(planChart), "Chart my plan: rent 900, fun 150").first.single().points.size)
        val session = RecordingSession(planChart, spendingChart)
        assertEquals("Spending", chartTurn(session, "Chart my spending").first.single().title)
        assertTrue(session.sent[1], "NUMBERS_NOT_GIVEN" in session.sent[1])
    }

    @Test fun `an answer about a chart that was refused goes back, and the second one is replaced`() {
        val session = RecordingSession(planChart, lookUp.text, final("Here is your chart."), final("Here is your chart."))
        val (charts, outcome) = chartTurn(session, "Chart my spending")
        assertEquals(emptyList<AssistantChart>(), charts)
        assertEquals(AssistantTurnOutcome.Answer(NO_CHART_ANSWER, authoritative = false), outcome)
        assertEquals(missingChartRequest(), session.sent.last())
    }

    @Test fun `when there is nothing to draw, the models explanation is the answer`() {
        val empty = chartCall("""{"type":"bar","title":"t","data":"spending","start":"2020-01-01","end":"2020-01-31"}""")
        val (_, outcome) = chartTurn(RecordingSession(empty, final("There was no spending then."), final("There was no spending then.")), "Chart my spending in January")
        assertEquals("There was no spending then.", (outcome as AssistantTurnOutcome.Answer).text)
    }
}
