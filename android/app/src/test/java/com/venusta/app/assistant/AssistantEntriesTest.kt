package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantEntriesTest {
    private val evalTools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
    private fun run(name: String, args: String) = evalTools.execute(name, JSONObject(args))
    private val evalLedger = EvalLedger.state
    private val today = LocalDate.now()
    private val ledger = FinanceState(
        currencyCode = "INR",
        financialAccounts = listOf(
            FinancialAccount(DEFAULT_BANK_ACCOUNT_ID, "Bank", FinancialAccountType.BANK),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH)
        ),
        transactions = listOf(Transaction("t", 25_000, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay()))
    )
    private val entryTools = FinanceAssistantTools({ ledger })
    private fun addEntry(args: String) = JSONObject(args).let { entryTools.execute(if (it.remove("type") == "income") "add_income" else "add_expense", it) }
    private val loanLedger = FinanceState(
        currencyCode = "EUR",
        financialAccounts = listOf(
            FinancialAccount(DEFAULT_BANK_ACCOUNT_ID, "Bank", FinancialAccountType.BANK),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH)
        )
    )
    private val loanTools = FinanceAssistantTools({ loanLedger })
    private fun addLoan(args: String) = loanTools.execute("add_loan", JSONObject(args))
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })

    @Test fun `several cards are described together and not saved`() {
        val drafts = listOf(
            run("add_expense", """{"amount":3.5,"category":"Food","account":"Cash"}""").draft!!,
            run("add_transfer", """{"amount":200,"from":"Bank","to":"Savings"}""").draft!!
        )
        val message = entriesReadyMessage(drafts) { "€${it / 100.0}" }
        assertTrue(message, message.startsWith("Ready to add 2 entries"))
        assertTrue(message, "transfer of €200.0 from Bank to Savings" in message)
        assertFalse(message, "saved." in message.lowercase())
    }

    @Test fun `the stored link round trips`() {
        val ref = SavedRecordRef(SavedRecordKind.TRANSFER, "t-1")
        assertEquals(ref, SavedRecordRef.decode(ref.encode()))
        assertNull(SavedRecordRef.decode(null))
        assertNull(SavedRecordRef.decode("UNKNOWN:x"))
        assertNull(SavedRecordRef.decode("LOAN:"))
    }

    @Test fun `an expense card shows its current values`() {
        val view = savedEntryView(SavedRecordRef(SavedRecordKind.TRANSACTION, "d5"), evalLedger)!!
        assertEquals("Expense", view.title)
        assertEquals(3_200L, view.amountMinor)
        assertTrue(view.rows.contains("Account" to "Cash"))
        assertTrue(view.rows.contains("Date" to "2026-12-10"))
        val edited = evalLedger.copy(transactions = evalLedger.transactions.map { if (it.id == "d5") it.copy(amountMinor = 4_000) else it })
        assertEquals(4_000L, savedEntryView(SavedRecordRef(SavedRecordKind.TRANSACTION, "d5"), edited)!!.amountMinor)
    }

    @Test fun `a loan and an investment card name their parts`() {
        val loan = savedEntryView(SavedRecordRef(SavedRecordKind.LOAN, "loan-a"), evalLedger)!!
        assertEquals("Loan · you borrowed", loan.title)
        assertTrue(loan.rows.contains("From" to "A"))
        val investment = savedEntryView(SavedRecordRef(SavedRecordKind.INVESTMENT_ENTRY, "ie1"), evalLedger)!!
        assertTrue(investment.rows.contains("Investment" to "Index fund"))
    }

    @Test fun `a deleted record has no card`() {
        assertNull(savedEntryView(SavedRecordRef(SavedRecordKind.TRANSACTION, "gone"), evalLedger))
    }

    @Test fun `an expense reads as note then details`() {
        val view = SavedEntryView("Expense", 240, false, listOf("Note" to "Bus ticket", "Category" to "Transport", "Account" to "Cash", "Date" to "2026-12-05"))
        val (headline, details) = view.compactLines()
        assertEquals("Bus ticket", headline)
        assertTrue(details, details.startsWith("Expense · Transport · Cash · 5 "))
    }

    @Test fun `a transfer shows its direction`() {
        val view = SavedEntryView("Transfer", 20_000, false, listOf("From" to "Bank", "To" to "Cash", "Date" to "2026-12-05"))
        val (headline, details) = view.compactLines()
        assertEquals("Transfer", headline)
        assertTrue(details, details.startsWith("Bank → Cash · "))
    }

    @Test fun `the ready message never claims a save`() {
        val draft = addEntry("""{"type":"expense","amount":120,"category":"Food","account":"Cash"}""").draft!!
        val message = entryReadyMessage(draft) { "₹${it / 100}" }
        assertTrue("nothing is saved yet" in message)
    }

    @Test fun `the ready message names a loan not income`() {
        val draft = addLoan("""{"direction":"borrowed","person":"A","amount":400,"account":"Bank","months":6}""").draft!!
        val message = entryReadyMessage(draft) { "€${it / 100}" }
        assertTrue(message, "loan" in message.lowercase())
        assertFalse(message, "income" in message.lowercase())
        assertTrue(message, "nothing is saved" in message.lowercase())
    }

    @Test fun `the saved message says what went into the ledger`() {
        val draft = addLoan("""{"direction":"borrowed","person":"A","amount":400,"account":"Bank","months":6}""").draft!!
        val message = savedSummary(draft) { "€${it / 100}" }
        assertTrue(message, message.startsWith("Saved a loan: you borrowed €400 from A into Bank on $today, due ${today.plusMonths(6)}."))
        assertTrue(message, "Edit" in message)
    }

    @Test fun `a proposed card says it is not in the ledger`() {
        val result = JSONObject(tools.execute("add_expense", JSONObject("""{"amount":12,"category":"Food","account":"Cash"}""")).resultJson)
        assertEquals(false, result.getBoolean("saved"))
        assertTrue(result.getString("next").contains("not in the ledger until the user taps Save"))
        assertTrue(result.getString("next").contains("the new card replaces it"))
    }
}
