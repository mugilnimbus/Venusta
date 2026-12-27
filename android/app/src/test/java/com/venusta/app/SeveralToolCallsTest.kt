package com.venusta.app

import android.net.Uri
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A model can ask for several tools in one reply, such as two expenses from one message. Each one must run. */
class SeveralToolCallsTest {
    private class Scripted(vararg replies: AiInferenceResponse) : AiInferenceSession {
        private val replies = ArrayDeque(replies.toList())
        val results = mutableListOf<List<Pair<String, String>>>()
        override val sessionId = "test"
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = replies.removeFirst()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = error("not used")
        override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit): AiInferenceResponse {
            this.results += results
            return replies.removeFirst()
        }
        override suspend fun close() = Unit
    }

    private fun expense(id: String, amount: String, note: String) =
        """{"type":"tool_call","id":"$id","name":"add_expense","arguments":{"amount":$amount,"category":"Food","note":"$note"}}"""

    private fun reply(text: String, vararg more: String) =
        AiInferenceResponse(text, AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0), moreToolCalls = more.toList())

    private fun cards(session: Scripted) = runBlocking {
        val text = "Spent 8 on coffee and 23.50 on groceries"
        (AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
            .run(session, text, text, "c") as AssistantTurnOutcome.Entries).drafts.map { it.amountMinor }
    }

    @Test
    fun twoExpensesInOneReplyBecomeTwoCards() {
        val session = Scripted(reply(expense("a", "8", "coffee"), expense("b", "23.5", "groceries")), reply(nativeTextDirective("Ready.")))
        assertEquals(listOf(800L, 2_350L), cards(session))
        assertEquals("every call gets its result", listOf("a", "b"), session.results.single().map { it.first })
    }

    @Test
    fun theSameCallTwiceIsOneCard() {
        val inOneReply = Scripted(reply(expense("a", "8", "coffee"), expense("b", "8", "coffee")), reply(nativeTextDirective("Ready.")))
        assertEquals(listOf(800L), cards(inOneReply))
        val withANewOne = Scripted(
            reply(expense("a", "8", "coffee")), reply(expense("b", "8", "coffee"), expense("c", "23.5", "groceries")), reply(nativeTextDirective("Ready."))
        )
        assertEquals(listOf(800L, 2_350L), cards(withANewOne))
        assertEquals(listOf(800L), cards(Scripted(reply(expense("a", "8", "coffee")), reply(expense("b", "8", "coffee")))))
    }
}
