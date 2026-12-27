package com.venusta.app.assistant

import com.venusta.app.data.Budget
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.RecordChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantChangesTest {
    private val lunch = Transaction("t1", 1_200, TransactionType.EXPENSE, "Food", "bank", 20_000)

    private fun change(action: AssistantChangeAction, command: LedgerCommand, rows: List<AssistantChangeRow> = emptyList()) =
        AssistantRecordChange(action, "Expense", "lunch", rows, command)

    @Test fun `a new or changed record opens in the editor, a deleted one does not`() {
        assertTrue(change(AssistantChangeAction.ADD, LedgerCommand.SaveBudget(null, Budget("Food", 30_000))).editableInApp)
        assertTrue(change(AssistantChangeAction.EDIT, LedgerCommand.SaveTransaction(lunch)).editableInApp)
        assertFalse(change(AssistantChangeAction.DELETE, LedgerCommand.Delete("personal:t1")).editableInApp)
    }

    @Test fun `the chat says what an edit changed, from what to what`() {
        val done = change(AssistantChangeAction.EDIT, LedgerCommand.SaveTransaction(lunch), listOf(AssistantChangeRow("Amount", "€10.00", "€12.00"), AssistantChangeRow("Note", null, "Pizza"))).doneText()
        assertTrue(done, done.startsWith("Changed lunch: amount €10.00 → €12.00; note — → Pizza"))
    }

    @Test fun `an undo survives a restart of the app`() {
        val undo = AssistantUndo("Edited lunch", listOf(RecordChange("TRANSACTION", "SELF", "t1", "{}", null)))
        assertEquals(undo, AssistantUndo.decode(undo.encode()))
        assertNull(AssistantUndo.decode("not an undo"))
    }
}
