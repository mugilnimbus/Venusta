package com.venusta.app.edits

import com.venusta.app.assistant.AssistantChangeAction
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntrySource
import com.venusta.app.assistant.AssistantInvestmentTerms
import com.venusta.app.assistant.AssistantLoanPaymentTerms
import com.venusta.app.assistant.AssistantLoanTerms
import com.venusta.app.assistant.AssistantRecordChange
import com.venusta.app.assistant.AssistantUndo
import com.venusta.app.assistant.LedgerCommand
import com.venusta.app.assistant.SavedRecordKind
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_SAVINGS_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.TransactionType
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ledger.LoanStanding
import com.venusta.app.ledger.loanStanding
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantCardEditsTest {
    private val day = LocalDate.of(2026, 5, 20)
    private val ledger = MemoryLedger(FinanceState(
        transfers = listOf(AccountTransfer("t", 10_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_SAVINGS_ACCOUNT_ID, day.toEpochDay(), receivedMinor = 9_000)),
        loans = listOf(Loan("l", "Asha", LoanDirection.BORROWED, 40_000, DEFAULT_BANK_ACCOUNT_ID, day.minusDays(30).toEpochDay()))
    ))
    private val cards = LedgerEdits(ledger).cards

    private fun card(amount: Long = 1_500) = AssistantEntryDraft(
        source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = amount, category = "Food",
        accountId = DEFAULT_BANK_ACCOUNT_ID, accountName = "Bank", date = day, note = "Lunch"
    )
    private fun change(command: LedgerCommand) = card().copy(change = AssistantRecordChange(AssistantChangeAction.EDIT, "Transfer", "Bank → Savings", emptyList(), command))

    @Test fun `each kind of card becomes its own kind of record`() {
        val kinds = listOf(
            card() to SavedRecordKind.TRANSACTION,
            card().copy(toAccountId = DEFAULT_SAVINGS_ACCOUNT_ID, toAccountName = "Savings") to SavedRecordKind.TRANSFER,
            card().copy(loan = AssistantLoanTerms(LoanDirection.BORROWED, "Ben", day.plusMonths(6))) to SavedRecordKind.LOAN,
            card().copy(loanPayment = AssistantLoanPaymentTerms("l", "Asha", LoanDirection.BORROWED)) to SavedRecordKind.LOAN_PAYMENT,
            card().copy(investment = AssistantInvestmentTerms(null, "Gold")) to SavedRecordKind.INVESTMENT_ENTRY
        )
        for ((card, kind) in kinds) {
            val before = ledger.state
            val outcome = cards.save(card)
            assertTrue("$kind: ${outcome.detail}", outcome.saved)
            assertEquals(kind, outcome.record?.kind)
            assertTrue("$kind has the id of the new record", LedgerRecords.diff(before, ledger.state).any { it.id == outcome.record?.id && it.before == null })
        }
    }

    @Test fun `a loan payment above the debt is interest`() {
        cards.save(card(amount = 41_000).copy(loanPayment = AssistantLoanPaymentTerms("l", "Asha", LoanDirection.BORROWED)))
        assertEquals(40_000L to 1_000L, ledger.state.loanPayments.single().let { it.principalMinor to it.interestMinor })
    }

    @Test fun `money for a friend without a date goes on one account`() {
        val lent = card(5_000).copy(loan = AssistantLoanTerms(LoanDirection.LENT, "Ben", null))
        assertEquals(SavedRecordKind.LOAN, cards.save(lent).record?.kind)
        assertEquals(SavedRecordKind.LOAN_PAYMENT, cards.save(lent).record?.kind)
        val ben = ledger.state.loans.single { it.counterparty == "Ben" }
        assertEquals(LoanStanding(10_000, LoanDirection.LENT), loanStanding(ben, ledger.state))
        assertTrue(cards.save(card(12_000).copy(loanPayment = AssistantLoanPaymentTerms(ben.id, "Ben", LoanDirection.LENT))).saved)
        assertEquals(LoanStanding(2_000, LoanDirection.BORROWED), loanStanding(ben, ledger.state))
        assertTrue(cards.save(card(2_000).copy(loanPayment = AssistantLoanPaymentTerms(ben.id, "Ben", LoanDirection.BORROWED))).saved)
        assertEquals("the user paid the rest back", 0L, loanStanding(ben, ledger.state).owedMinor)
    }

    @Test fun `a card is not saved into an account that was closed`() {
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts.map { if (it.id == DEFAULT_BANK_ACCOUNT_ID) it.copy(active = false) else it })
        val outcome = cards.save(card())
        assertFalse(outcome.saved)
        assertTrue(outcome.detail, "no longer active" in outcome.detail)
    }

    @Test fun `a delete card removes the record it names, once`() {
        val delete = change(LedgerCommand.Delete("transfer:t"))
        assertTrue(cards.save(delete).saved)
        assertTrue(ledger.state.transfers.isEmpty())
        assertFalse(cards.save(delete).saved)
    }

    @Test fun `undo puts the ledger back`() {
        val before = ledger.state
        cards.save(change(LedgerCommand.Delete("loan:l")))
        assertNull(cards.undo(AssistantUndo("Deleted", LedgerRecords.diff(before, ledger.state))))
        assertEquals(before, ledger.state)
    }

    @Test fun `undo never overwrites a later edit`() {
        val before = ledger.state
        cards.save(change(LedgerCommand.SaveTransfer(before.transfers.single().copy(note = "Holiday"))))
        val undo = AssistantUndo("Edited", LedgerRecords.diff(before, ledger.state))
        ledger.state = ledger.state.copy(transfers = ledger.state.transfers.map { it.copy(note = "Mine") })
        assertNotNull(cards.undo(undo))
        assertEquals("Mine", ledger.state.transfers.single().note)
    }

    @Test fun `a setting changes and undo restores the old value`() {
        assertTrue(cards.applySetting("month_start", "15"))
        val undo = AssistantUndo("Month start", settingKey = "month_start", settingBefore = "1", settingAfter = "15")
        assertNull(cards.undo(undo))
        assertEquals(1, ledger.state.monthStartDay)
        assertNotNull("the value is no longer the one that the assistant set", cards.undo(undo))
    }

    @Test fun `a photo entry holds what was read and no photo`() {
        val lines = listOf(InvoiceLineCandidate(description = "Bread", amountMinor = 1_500, category = "Food", confidence = 1f, categoryReason = "", source = CategorySuggestionSource.USER_REVIEW))
        val scanned = card().copy(source = AssistantEntrySource.PHOTO, note = "Corner Market", lines = lines, paymentMethod = "Card", totalCrossChecked = true)
        val saved = ledger.state.transactions.toSet().let { known -> assertTrue(cards.save(scanned).saved); ledger.state.transactions.single { it !in known } }
        assertEquals(listOf("Corner Market", 1_500L, "Card"), listOf(saved.note, saved.amountMinor, saved.paymentMethod))
        assertEquals(listOf("Bread"), saved.lineItems.map { it.description })
        assertTrue(saved.attachments.isEmpty())
    }

    @Test fun `a card between currencies waits in Review for the real amount`() {
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts + FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
        val before = ledger.state
        val transfer = card().copy(toAccountId = "inr", toAccountName = "Indian bank")
        val fromIndia = card().copy(accountId = "inr", accountName = "Indian bank")
        listOf(
            transfer, fromIndia.copy(loanPayment = AssistantLoanPaymentTerms("l", "Asha", LoanDirection.BORROWED)), fromIndia.copy(investment = AssistantInvestmentTerms(null, "Gold"))
        ).forEach { card ->
            val outcome = cards.save(card)
            assertTrue("${card.kind}: ${outcome.detail}", !outcome.saved && "Open Review" in outcome.detail)
        }
        assertEquals("nothing was saved, not even the new investment", before, ledger.state)
        assertTrue(cards.save(transfer.copy(receivedMinor = 135_000)).saved)
        assertEquals(135_000L, ledger.state.transfers.first { it.toAccount == "inr" }.receivedMinor)
    }
}
