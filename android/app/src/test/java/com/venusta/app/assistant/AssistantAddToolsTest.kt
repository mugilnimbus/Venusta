package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantAddToolsTest {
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
    private val evalTools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
    private fun run(name: String, args: String) = evalTools.execute(name, JSONObject(args))
    private fun status(result: AssistantToolResult) = JSONObject(result.resultJson).getString("status")

    @Test fun `a clean expense is ready to save`() {
        val result = addEntry("""{"type":"expense","amount":120,"category":"food","account":"Cash"}""")
        val draft = assertNotNull(result.draft).let { result.draft!! }
        assertEquals(12_000L, draft.amountMinor)
        assertEquals("Food", draft.category)
        assertEquals(DEFAULT_CASH_ACCOUNT_ID, draft.accountId)
        assertTrue(draft.canSaveDirectly)
        assertFalse(JSONObject(result.resultJson).getBoolean("saved"))
    }

    @Test fun `a likely duplicate needs review`() {
        val draft = addEntry("""{"type":"expense","amount":250,"category":"Food","account":"Bank"}""").draft!!
        assertFalse(draft.canSaveDirectly)
    }

    @Test fun `an unnamed account is chosen with a warning`() {
        val draft = addEntry("""{"type":"expense","amount":90,"category":"Food"}""").draft!!
        assertTrue(draft.warnings.any { "No account" in it })
    }

    @Test fun `bad arguments are refused without a draft`() {
        listOf(
            """{"type":"expense","amount":0,"category":"Food"}""",
            """{"type":"expense","amount":10,"category":"Food","date":"${today.plusDays(1)}"}"""
        ).forEach { args ->
            val result = addEntry(args)
            assertNull(args, result.draft)
            assertEquals(args, "ERROR", JSONObject(result.resultJson).getString("status"))
        }
    }

    @Test fun `other is sent back once for a real name`() {
        val args = """{"type":"expense","amount":45,"category":"Other","account":"Bank","note":"guitar strings"}"""
        val first = addEntry(args)
        assertNull(first.draft)
        assertTrue(JSONObject(first.resultJson).toString().contains("VAGUE_CATEGORY"))
        assertEquals("Other", addEntry(args).draft!!.category)
    }

    @Test fun `a note that names a known kind replaces other`() {
        val draft = addEntry("""{"type":"expense","amount":3,"category":"Other","account":"Cash","note":"Coffee"}""").draft!!
        assertEquals("Food", draft.category)
        assertNull(draft.pendingCategory)
    }

    @Test fun `small argument mistakes still find the answer`() {
        fun status(tool: String, args: String) = JSONObject(entryTools.execute(tool, JSONObject(args)).resultJson).optString("status")
        assertFalse("ERROR" == status("get_details", """{"area":"loans","name":"loans"}"""))
        assertFalse("ERROR" == status("find_activity", """{"person":"A"}"""))
        assertFalse("ERROR" == status("find_activity", """{"text":"petrol","amount":40}"""))
        assertTrue(entryTools.execute("edit_entry", JSONObject("""{"ref":"card_1","amount":15}""")).resultJson.contains("add tool again"))
    }

    @Test fun `a category nothing matches is asked about on the card`() {
        val draft = addEntry("""{"type":"expense","amount":10,"category":"rockets","account":"Cash"}""").draft!!
        assertEquals("Rockets", draft.pendingCategory)
        assertFalse(draft.canSaveDirectly)
        val accepted = draft.withCategory("Rockets", "Rockets")
        assertTrue(accepted.canSaveDirectly)
        assertEquals("Rockets", accepted.category)
        assertEquals("Fun", draft.withCategory("Rockets", "Fun").category)
        // A name that clearly means an existing category needs no question.
        assertEquals("Food", addEntry("""{"type":"expense","amount":10,"category":"Groceries","account":"Cash"}""").draft!!.category)
    }

    @Test fun `income uses income categories only`() {
        assertNull(addEntry("""{"type":"income","amount":10,"category":"Food"}""").draft)
        assertEquals(TransactionType.INCOME, addEntry("""{"type":"income","amount":10,"category":"Salary","account":"Bank"}""").draft!!.type)
    }

    @Test fun `money borrowed from a friend becomes a loan card`() {
        val result = addLoan("""{"direction":"borrowed","person":"A","amount":400,"account":"Bank","months":6}""")
        val draft = result.draft!!
        val loan = draft.loan!!
        assertEquals(LoanDirection.BORROWED, loan.direction)
        assertEquals("A", loan.counterparty)
        assertEquals(today.plusMonths(6), loan.dueDate)
        assertEquals(40_000L, draft.amountMinor)
        assertEquals(DEFAULT_BANK_ACCOUNT_ID, draft.accountId)
        assertTrue(draft.canSaveDirectly)
        assertFalse(JSONObject(result.resultJson).getBoolean("saved"))
    }

    @Test fun `a due date can be given instead of months`() {
        val due = today.plusDays(45)
        val loan = addLoan("""{"direction":"lent","person":"Sam","amount":50,"account":"Cash","due":"$due"}""").draft!!.loan!!
        assertEquals(LoanDirection.LENT, loan.direction)
        assertEquals(due, loan.dueDate)
    }

    @Test fun `bad loan arguments are refused without a draft`() {
        listOf(
            """{"direction":"borrowed","person":"A","amount":400,"account":"Bank"}""",
            """{"direction":"gift","person":"A","amount":400,"months":6}""",
            """{"direction":"borrowed","amount":400,"months":6}""",
            """{"direction":"borrowed","person":"A","amount":0,"months":6}""",
            """{"direction":"borrowed","person":"A","amount":400,"months":0}""",
            """{"direction":"borrowed","person":"A","amount":400,"due":"${today.minusDays(1)}"}""",
            """{"direction":"borrowed","person":"A","amount":400,"months":6,"date":"${today.plusDays(1)}"}"""
        ).forEach { args ->
            val result = addLoan(args)
            assertNull(args, result.draft)
            assertEquals(args, "ERROR", JSONObject(result.resultJson).getString("status"))
        }
    }

    @Test fun `an expense and an income get their own kinds`() {
        val expense = run("add_expense", """{"amount":3.5,"category":"Food","account":"Cash"}""").draft!!
        assertEquals(AssistantEntryKind.EXPENSE, expense.kind)
        assertEquals(350L, expense.amountMinor)
        val income = run("add_income", """{"amount":300,"category":"Freelance","account":"Bank","date":"2026-12-14"}""").draft!!
        assertEquals(AssistantEntryKind.INCOME, income.kind)
        assertEquals(TransactionType.INCOME, income.type)
    }

    @Test fun `a transfer names both accounts and is neither income nor spending`() {
        val draft = run("add_transfer", """{"amount":200,"from":"Bank","to":"Savings"}""").draft!!
        assertEquals(AssistantEntryKind.TRANSFER, draft.kind)
        assertEquals("Bank", draft.accountName)
        assertEquals("Savings", draft.toAccountName)
        assertTrue(draft.canSaveDirectly)
        val same = run("add_transfer", """{"amount":200,"from":"Bank","to":"Bank"}""")
        assertNull(same.draft)
        assertEquals("ERROR", status(same))
    }

    @Test fun `a loan payment finds the loan and its account`() {
        val draft = run("add_loan_payment", """{"person":"A","amount":100}""").draft!!
        assertEquals(AssistantEntryKind.LOAN_PAYMENT, draft.kind)
        assertEquals(LoanDirection.BORROWED, draft.loanPayment!!.direction)
        assertEquals("Bank", draft.accountName)
        assertEquals(TransactionType.EXPENSE, draft.type)
        // A owes nothing more than 400, so 500 is refused before any card.
        val tooMuch = run("add_loan_payment", """{"person":"A","amount":500}""")
        assertNull(tooMuch.draft)
        assertEquals("ERROR", status(tooMuch))
    }

    @Test fun `an investment tops up a known one or starts a new one`() {
        val topUp = run("add_investment", """{"name":"my index fund","amount":300,"account":"Bank"}""").draft!!
        assertEquals("inv-index", topUp.investment!!.investmentId)
        val fresh = run("add_investment", """{"name":"Computer","amount":1150,"account":"Bank","date":"2026-04-22"}""").draft!!
        assertNull(fresh.investment!!.investmentId)
        assertEquals("Computer", fresh.investment!!.name)
    }

    @Test fun `add loan takes person as the plain name`() {
        val draft = run("add_loan", """{"direction":"BORROWED","person":"B","amount":400,"months":6,"account":"Bank"}""").draft!!
        assertEquals(AssistantEntryKind.LOAN, draft.kind)
        assertEquals("B", draft.loan!!.counterparty)
    }

    @Test fun `a transfer to another currency needs the amount that arrived`() {
        val state = EvalLedger.state.copy(financialAccounts = EvalLedger.state.financialAccounts + FinancialAccount("tokyo", "Tokyo bank", FinancialAccountType.BANK, currencyCode = "JPY"))
        val tools = FinanceAssistantTools({ state }, { EvalLedger.today })
        val asked = tools.execute("add_transfer", JSONObject("""{"amount":200,"from":"Bank","to":"Tokyo bank"}"""))
        assertNull(asked.draft)
        assertTrue(asked.resultJson, "how much JPY arrived" in asked.resultJson)
        assertEquals(3_250_000L, tools.execute("add_transfer", JSONObject("""{"amount":200,"from":"Bank","to":"Tokyo bank","received":32500}""")).draft!!.receivedMinor)
        assertNull("one currency has one amount", run("add_transfer", """{"amount":200,"from":"Bank","to":"Savings","received":200}""").draft!!.receivedMinor)
    }
}
