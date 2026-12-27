package com.venusta.app.ui.entry

import com.venusta.app.assistant.AssistantChangeAction
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntrySource
import com.venusta.app.assistant.AssistantInvestmentTerms
import com.venusta.app.assistant.AssistantLoanPaymentTerms
import com.venusta.app.assistant.AssistantRecordChange
import com.venusta.app.assistant.LedgerCommand
import com.venusta.app.assistant.SavedRecordKind
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenEditorTest {
    private val lunch = Transaction("t1", 1_200, TransactionType.EXPENSE, "Food", "bank", 20_000)
    private val loan = Loan("l", "Asha", LoanDirection.BORROWED, 40_000, "bank", 19_000)
    private val payment = LoanPayment("p", "l", 10_000, 10_000, 0, "bank", 19_100)
    private val ledger = FinanceState(transactions = listOf(lunch), loans = listOf(loan), loanPayments = listOf(payment))
    private val card = AssistantEntryDraft(
        id = "card", source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 35_000, category = "Food",
        accountId = "bank", accountName = "Bank", date = LocalDate.ofEpochDay(20_000), note = "Lunch"
    )
    private fun change(action: AssistantChangeAction, command: LedgerCommand) = card.copy(change = AssistantRecordChange(action, "Expense", "lunch", emptyList(), command))

    @Test fun `a new entry card opens as a new record that belongs to the card`() {
        val editor = editorForCard(card, ledger)!!
        val entry = (editor.content as EditorContent.Entry).item!!
        assertEquals(listOf<Any>(35_000L, "Food", "bank", "Lunch"), listOf(entry.amountMinor, entry.category, entry.account, entry.note))
        assertNull("nothing is replaced", editor.recordId)
        assertEquals("card", editor.cardId)
    }

    @Test fun `a loan payment card splits the amount into debt and interest`() {
        val content = editorForCard(card.copy(loanPayment = AssistantLoanPaymentTerms("l", "Asha", LoanDirection.BORROWED)), ledger)!!.content as EditorContent.Payment
        assertEquals(30_000L to 5_000L, content.item!!.let { it.principalMinor to it.interestMinor })
    }

    @Test fun `a card for an unknown investment also creates the investment`() {
        val content = editorForCard(card.copy(investment = AssistantInvestmentTerms(null, "Gold")), ledger)!!.content as EditorContent.InvestmentRecord
        assertTrue(content.isNewInvestment)
        assertEquals("Gold", content.investment.name)
        assertEquals(content.investment.id, content.item.investmentId)
    }

    @Test fun `an edit card replaces its record, an add card does not`() {
        assertEquals("t1", editorForCard(change(AssistantChangeAction.EDIT, LedgerCommand.SaveTransaction(lunch)), ledger)!!.recordId)
        assertNull(editorForCard(change(AssistantChangeAction.ADD, LedgerCommand.SaveTransaction(lunch)), ledger)!!.recordId)
    }

    @Test fun `there is no editor for a delete or for a loan that is gone`() {
        assertNull(editorForCard(change(AssistantChangeAction.DELETE, LedgerCommand.Delete("personal:t1")), ledger))
        assertNull(editorForCard(card.copy(loanPayment = AssistantLoanPaymentTerms("gone", "Asha", LoanDirection.BORROWED)), ledger))
    }

    @Test fun `a saved record opens as the ledger has it now`() {
        assertEquals(OpenEditor(EditorContent.Entry(lunch), "t1"), editorForSaved(SavedRecordRef(SavedRecordKind.TRANSACTION, "t1"), ledger))
        assertEquals(OpenEditor(EditorContent.Payment(loan, payment), "p"), editorForSaved(SavedRecordRef(SavedRecordKind.LOAN_PAYMENT, "p"), ledger))
        assertNull(editorForSaved(SavedRecordRef(SavedRecordKind.TRANSFER, "gone"), ledger))
    }
}
