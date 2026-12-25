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

    @Test
    fun aNumberInsideAnotherNumberIsNotAMatch() {
        assertFalse(numbersAreGrounded("You spent 60 EUR.", """{"total":"160.00 EUR"}"""))
        assertTrue(numbersAreGrounded("You spent 12 EUR on 5 Dec.", """{"total":"12.00 EUR","date":"2026-12-05"}"""))
        assertTrue(statesUnknownMoney("That is $60.", "160.00"))
        assertFalse(statesUnknownMoney("You have 3 loans since 2026.", ""))
    }
}
