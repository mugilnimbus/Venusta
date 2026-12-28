package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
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
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })

    @Test fun `several cards are described together and not saved`() {
        val drafts = listOf(
            run("add_expense", """{"amount":3.5,"category":"Food","account":"Cash"}""").draft!!,
            run("add_transfer", """{"amount":200,"from":"Bank","to":"Savings"}""").draft!!
        )
        val message = entriesReadyMessage(drafts, loanLedger)
        assertTrue(message, message.startsWith("Ready to add 2 entries"))
        assertTrue(message, "transfer of €200.00 from Bank to Savings" in message)
        assertFalse(message, "saved." in message.lowercase())
    }

    @Test fun `the stored link round trips`() {
        val ref = SavedRecordRef(SavedRecordKind.TRANSFER, "t-1")
        assertEquals(ref, SavedRecordRef.decode(ref.encode()))
        assertNull(SavedRecordRef.decode(null))
        assertNull(SavedRecordRef.decode("UNKNOWN:x"))
        assertNull(SavedRecordRef.decode("LOAN:"))
    }

    @Test fun `the card of money on a friend's account says which way it went`() {
        fun money(id: String, kind: LoanEntryKind) = LoanPayment(id, "asha", 2_500, 2_500, 0, DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay(), kind = kind)
        val asha = Loan("asha", "Asha", LoanDirection.LENT, 5_000, DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay(), planType = LoanPlanType.OPEN)
        val state = loanLedger.copy(loans = listOf(asha), loanPayments = listOf(money("more", LoanEntryKind.ADVANCE), money("back", LoanEntryKind.REPAYMENT)))
        fun title(id: String) = savedEntryView(SavedRecordRef(SavedRecordKind.LOAN_PAYMENT, id), state)!!.title
        assertEquals("Loan · you lent", title("more"))
        assertEquals("Loan payment · paid back to you", title("back"))
    }

    @Test fun `a deleted record has no card`() {
        assertNull(savedEntryView(SavedRecordRef(SavedRecordKind.TRANSACTION, "gone"), evalLedger))
    }

    @Test fun `the ready message never claims a save`() {
        val draft = addEntry("""{"type":"expense","amount":120,"category":"Food","account":"Cash"}""").draft!!
        val message = entryReadyMessage(draft, ledger)
        assertTrue("nothing is saved yet" in message)
    }

    @Test fun `a proposed card says it is not in the ledger`() {
        val result = JSONObject(tools.execute("add_expense", JSONObject("""{"amount":12,"category":"Food","account":"Cash"}""")).resultJson)
        assertEquals(false, result.getBoolean("saved"))
        assertTrue(result.getString("next").contains("not in the ledger until the user taps Save"))
        assertTrue(result.getString("next").contains("the new card replaces it"))
    }
}
