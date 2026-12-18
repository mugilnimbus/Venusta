package com.venusta.app

import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeCardEditTest {
    private val lunch = Transaction("t1", 1_200, TransactionType.EXPENSE, "Food", "bank", 20_000)

    private fun change(action: AssistantChangeAction, command: LedgerCommand) =
        AssistantRecordChange(action, "Expense", "lunch", emptyList(), command)

    @Test
    fun newAndChangedEntriesOpenInTheEditor() {
        assertTrue(change(AssistantChangeAction.ADD, LedgerCommand.SaveTransaction(lunch)).editableInApp)
        assertTrue(change(AssistantChangeAction.EDIT, LedgerCommand.SaveTransaction(lunch)).editableInApp)
    }

    @Test
    fun budgetsAndOtherRecordsOpenInTheirEditorsToo() {
        assertTrue(change(AssistantChangeAction.ADD, LedgerCommand.SaveBudget(null, com.venusta.app.data.Budget("Food", 30_000))).editableInApp)
    }

    @Test
    fun aDeleteHasNothingToEdit() {
        assertFalse(change(AssistantChangeAction.DELETE, LedgerCommand.Delete("transaction:t1")).editableInApp)
    }
}
