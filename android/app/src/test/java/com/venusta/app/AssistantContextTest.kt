package com.venusta.app

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What the model is told about the ledger when the overview cannot hold all of it. */
class AssistantContextTest {
    private val today = LocalDate.of(2026, 12, 15)

    private fun ledger(accounts: Int) = FinanceState(
        currencyCode = "EUR",
        financialAccounts = (1..accounts).map { FinancialAccount("acc-$it", "Account $it", FinancialAccountType.BANK, openingBalanceMinor = it * 100L) }
    )

    @Test
    fun overviewSaysHowManyAccountsItLeftOut() {
        val overview = FinanceAssistantTools.ledgerOverview(ledger(35), today)
        assertTrue(overview, overview.contains("Account 30 (bank account)"))
        assertFalse(overview, overview.contains("Account 31 (bank account)"))
        assertTrue(overview, overview.contains("and 5 more accounts (not listed; use get_details)"))
    }

    @Test
    fun overviewOfASmallLedgerHasNoMarker() {
        val overview = FinanceAssistantTools.ledgerOverview(ledger(3), today)
        assertFalse(overview, overview.contains("more accounts"))
    }
}
