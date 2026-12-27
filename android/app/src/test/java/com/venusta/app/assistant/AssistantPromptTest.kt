package com.venusta.app.assistant

import com.venusta.app.data.AccountNature
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPromptTest {
    private val today = LocalDate.of(2026, 12, 15)
    private fun ledger(accounts: Int) = FinanceState(
        currencyCode = "EUR",
        financialAccounts = (1..accounts).map { FinancialAccount("acc-$it", "Account $it", FinancialAccountType.BANK, openingBalanceMinor = it * 100L) }
    )
    private val overviewDay = LocalDate.now()
    private val overviewLedger = FinanceState(
        currencyCode = "EUR",
        financialAccounts = listOf(
            FinancialAccount(DEFAULT_BANK_ACCOUNT_ID, "Bank", FinancialAccountType.BANK),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH),
            FinancialAccount("card", "Visa", FinancialAccountType.CREDIT_CARD, nature = AccountNature.LIABILITY)
        ),
        transactions = listOf(
            Transaction("pay", 120_000, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, overviewDay.toEpochDay()),
            Transaction("shop", 5_000, TransactionType.EXPENSE, "Shopping", "card", overviewDay.toEpochDay())
        ),
        loans = listOf(Loan("l", "A", LoanDirection.BORROWED, 40_000, DEFAULT_BANK_ACCOUNT_ID, overviewDay.toEpochDay(), firstDueEpochDay = overviewDay.plusMonths(6).toEpochDay()))
    )

    @Test fun `overview says how many accounts it left out`() {
        val overview = AssistantPrompt.ledgerOverview(ledger(35), today)
        assertTrue(overview, overview.contains("Account 30 (bank account)"))
        assertFalse(overview, overview.contains("Account 31 (bank account)"))
        assertTrue(overview, overview.contains("and 5 more accounts (not listed; use get_details)"))
    }

    @Test fun `overview of a small ledger has no marker`() {
        val overview = AssistantPrompt.ledgerOverview(ledger(3), today)
        assertFalse(overview, overview.contains("more accounts"))
    }

    @Test fun `system prompt is compact and delegates all finance facts`() {
        val prompt = AssistantPrompt.systemPrompt(AssistantToolSet.FULL)

        // The tools go in a field of their own; defaultResultsFitTheDefaultOnDeviceContext checks the whole budget.
        assertTrue(prompt.length < 2_200)
        assertTrue(prompt.contains("only from tool results"))
        assertTrue(prompt.contains("can be undone"))
        assertTrue(prompt.contains("stay with the user"))
        assertFalse(prompt.contains("CURRENT_MONTH"))
        assertFalse(prompt.contains("OCR"))
    }

    @Test fun `session context is small and contains no database entities`() {
        val context = AssistantPrompt.contextJson(FinanceState(), "HOME", LocalDate.of(2026, 8, 26), 2)

        assertTrue(context.length < 500)
        assertEquals("2026-08-26", JSONObject(context).getString("today"))
        assertFalse(context.contains("accounts"))
        assertFalse(context.contains("categories"))
    }

    @Test fun `the overview lists accounts loans and categories with exact amounts`() {
        val overview = AssistantPrompt.ledgerOverview(overviewLedger, overviewDay)
        assertTrue(overview, "Bank (bank account) EUR 1600.00" in overview)
        assertTrue(overview, "Visa (credit card) owes EUR 50.00" in overview)
        assertTrue(overview, "owe A EUR 400.00" in overview)
        assertTrue(overview, overview.lines().first { it.startsWith("Expense categories:") }.contains("Food"))
    }

    @Test fun `the overview stays small`() {
        assertTrue(AssistantPrompt.ledgerOverview(overviewLedger, overviewDay).length < 1_500)
    }

    @Test fun `the overview gives each total in every currency`() {
        val state = FinanceState(currencyCode = "EUR", financialAccounts = listOf(
            FinancialAccount("eur", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000),
            FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, openingBalanceMinor = 500_000, currencyCode = "INR")
        ))
        val overview = AssistantPrompt.ledgerOverview(state, LocalDate.of(2026, 5, 1))
        assertTrue(overview, "available EUR 1000.00 and INR 5000.00; net worth EUR 1000.00 and INR 5000.00; owed to you EUR 0.00" in overview)
    }
}
