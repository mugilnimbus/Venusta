package com.venusta.app

import android.net.Uri
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant never shows an amount that no tool result, no overview and no user message contains. */
class UncheckedAmountTest {
    private class Scripted(vararg replies: String) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        val sent = mutableListOf<String>()
        override val sessionId = "test"
        private fun next(input: String): AiInferenceResponse { sent += input; return AiInferenceResponse(replies.removeFirst(), AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0)) }
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next(prompt)
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next(resultJson)
        override suspend fun close() = Unit
    }

    private val question = "How much did I spend this month"
    private fun final(text: String) = nativeTextDirective(text)
    private fun run(session: Scripted, facts: String = "", text: String = question) = runBlocking {
        AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(session, text, text, "c", knownFacts = facts) as AssistantTurnOutcome.Answer
    }

    @Test
    fun anAmountFromMemoryIsLookedUpBeforeItIsShown() {
        val session = Scripted(
            final("You spent 60 EUR this month."), final("You spent 60 EUR this month."),
            """{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}""", final("Here is what I found.")
        )
        val answer = run(session)
        assertEquals("Here is what I found.", answer.text)
        assertFalse("No number, so no mark that numbers were checked", answer.authoritative)
        assertTrue(session.sent[2], session.sent[2].contains("find_activity"))
    }

    @Test
    fun anAmountThatIsNeverLookedUpIsNotShown() {
        val answer = run(Scripted(final("You spent 60 EUR."), final("You spent 60 EUR."), final("It is 60 EUR.")))
        assertFalse(answer.text, answer.text.contains("60"))
        assertFalse(answer.authoritative)
    }

    @Test
    fun anAmountFromTheOverviewOrTheUserAndAnAnswerWithoutMoneyPass() {
        assertEquals("You have €1,988.00.", run(Scripted(final("You have €1,988.00."), final("You have €1,988.00.")), facts = "Bank: 1988.00 EUR").text)
        assertEquals("You had lunch with Anna on 25 December 2026.", run(Scripted(final("x"), final("You had lunch with Anna on 25 December 2026."))).text)
        assertEquals("Yes, 12 EUR is a fair price.", run(Scripted(final("x"), final("Yes, 12 EUR is a fair price.")), text = "Is 12 a fair price?").text)
    }

    /** "How much does it cost?" after a checked reply once got an unrelated balance, because the right amount was refused. */
    @Test
    fun aCheckedReplyMayBeRepeatedUntilTheRecordsChange() {
        val checked = CheckedReply()
        val state = EvalLedger.state
        checked.record(AssistantTurnOutcome.Answer("Netflix costs 15.99 EUR.", authoritative = true), state)
        checked.record(AssistantTurnOutcome.Answer("Maybe 99 EUR.", authoritative = false), state)
        assertTrue(checked.knownFacts("overview", state).contains("15.99"))
        assertFalse(checked.knownFacts("overview", state).contains("99 EUR.".prependIndent("Maybe ")))
        assertEquals("overview", checked.knownFacts("overview", state.copy(transactions = state.transactions.drop(1))))
        assertEquals("It costs 15.99 EUR.", run(Scripted(final("x"), final("It costs 15.99 EUR.")), facts = checked.knownFacts("", state)).text)
    }

    /** A right balance once turned into "I don't have enough information", because the check asked again. */
    @Test
    fun anAnswerFromTheKnownFactsIsNotCheckedAgain() {
        val balance = Scripted(final("Your bank balance is EUR 4374.01."))
        assertEquals("Your bank balance is EUR 4374.01.", run(balance, facts = "Bank EUR 4374.01", text = "What is my bank balance?").text)
        assertEquals(1, balance.sent.size)
        // The message may be an entry to record, and an amount can match a balance by chance.
        val entry = Scripted(final("Noted, EUR 8.00 for coffee."), final("Noted, EUR 8.00 for coffee."))
        run(entry, facts = "Cash EUR 8.00", text = "8 for coffee")
        assertEquals(2, entry.sent.size)
    }

    /** "Hi" once cost two replies, and stood in the chat twice, because "How can I help you?" counted as a question to check. */
    @Test
    fun aGreetingIsNotCheckedAndACheckDoesNotRepeatTheUsersWords() {
        for (text in listOf("Hi", "hello there!", "Good morning, ", "Thanks a lot.")) {
            val session = Scripted("""{"type":"clarification","message":"How can I help you?"}""")
            val outcome = runBlocking {
                AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE).run(session, text, text, "c")
            }
            assertEquals("How can I help you?", (outcome as AssistantTurnOutcome.Clarification).text)
            assertEquals(listOf(text), session.sent)
        }
        for (text in listOf("OK", "Yes", "Hi, how much do I have?", "Thanks, and last month?", question)) assertFalse(text, isGreeting(text))
        val checked = Scripted(final("You spent 60 EUR."), final("You spent 60 EUR."), final("It is 60 EUR."))
        run(checked)
        assertEquals(3, checked.sent.size)
        assertEquals(listOf(question), checked.sent.filter { question in it })
    }

    @Test
    fun aNumberInsideAnotherNumberIsNotAMatch() {
        assertFalse(numbersAreGrounded("You spent 60 EUR.", """{"total":"160.00 EUR"}"""))
        assertTrue(numbersAreGrounded("You spent 12 EUR on 5 Dec.", """{"total":"12.00 EUR","date":"2026-12-05"}"""))
        assertTrue(statesUnknownMoney("That is $60.", "160.00"))
        assertFalse(statesUnknownMoney("You have 3 loans since 2026.", ""))
    }
}
