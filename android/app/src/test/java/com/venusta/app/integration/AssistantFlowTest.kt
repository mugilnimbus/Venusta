package com.venusta.app.integration

import android.net.Uri
import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantToolSet
import com.venusta.app.assistant.AssistantTurnOutcome
import com.venusta.app.assistant.AssistantTurnRunner
import com.venusta.app.assistant.AssistantUndo
import com.venusta.app.assistant.FinanceAssistantTools
import com.venusta.app.edits.LedgerEdits
import com.venusta.app.edits.MemoryLedger
import com.venusta.app.eval.EvalLedger
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ui.entry.EditorContent
import com.venusta.app.ui.entry.editorForCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A chat message on its whole way: the tool call of the model, the card, the user's Save, the ledger, and Undo. */
class AssistantFlowTest {
    private val ledger = MemoryLedger(EvalLedger.state)
    private val edits = LedgerEdits(ledger)

    /** A model that asks for one tool. */
    private class OneCall(private val name: String, private val arguments: String) : AiInferenceSession {
        override val sessionId = "test"
        private fun reply() = AiInferenceResponse("""{"type":"tool_call","id":"1","name":"$name","arguments":$arguments}""", AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0))
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = reply()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = reply()
        override fun keepToolResults(results: List<Pair<String, String>>) = Unit
        override suspend fun close() = Unit
    }

    private fun card(userText: String, tool: String, arguments: String): AssistantEntryDraft = runBlocking {
        val runner = AssistantTurnRunner(FinanceAssistantTools({ ledger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
        (runner.run(OneCall(tool, arguments), userText, userText, "c") as AssistantTurnOutcome.Entries).drafts.single()
    }

    private val message = "I paid 12.50 for lunch in cash"
    private val arguments = """{"amount":12.50,"category":"Eating out","account":"Cash","note":"lunch"}"""

    @Test fun `nothing is saved before the user taps Save`() {
        card(message, "add_expense", arguments)
        assertEquals(EvalLedger.state, ledger.state)
    }

    @Test fun `the saved entry is what the card showed, and undo removes it`() {
        val card = card(message, "add_expense", arguments)
        val outcome = edits.cards.save(card)
        assertTrue(outcome.detail, outcome.saved)
        val entry = ledger.state.transactions.first { it.id == outcome.record!!.id }
        assertEquals(listOf<Any>(1_250L, "Eating out", card.accountId, "lunch", EvalLedger.today.toEpochDay()), listOf(entry.amountMinor, entry.category, entry.account, entry.note, entry.epochDay))

        val undo = AssistantUndo("Added", LedgerRecords.diff(EvalLedger.state, ledger.state))
        assertNull(edits.cards.undo(undo))
        assertEquals(EvalLedger.state, ledger.state)
    }

    @Test fun `the editor of a card starts with the values of the card`() {
        val card = card(message, "add_expense", arguments)
        val entry = (editorForCard(card, ledger.state)!!.content as EditorContent.Entry).item!!
        assertEquals(listOf<Any>(card.amountMinor, card.category, card.accountId, card.note), listOf(entry.amountMinor, entry.category, entry.account, entry.note))
    }
}
