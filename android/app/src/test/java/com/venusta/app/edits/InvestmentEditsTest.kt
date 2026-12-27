package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvestmentEditsTest {
    private val day = LocalDate.of(2026, 2, 1)
    private val ledger = MemoryLedger()
    private val investments = InvestmentEdits(ledger)

    private fun entry(type: InvestmentEntryType, personal: String? = null, from: String? = null, to: String? = null, id: String = "e") =
        investments.saveInvestmentEntry(id, "fund", type, 50_000, "", personal, from, to, 0, 0, "", day, "")

    @Test fun `a new business starts with a bank account of its own`() {
        investments.saveInvestment(null, "Bakery", InvestmentKind.STARTUP, 6_000, day, "")
        investments.saveInvestment("fund", "Index fund", InvestmentKind.PASSIVE, 10_000, day, "")
        assertEquals(listOf("Business bank"), ledger.state.investmentAccounts.map { it.name })
    }

    @Test fun `ownership is more than nothing and at most everything`() {
        investments.saveInvestment(null, "A", InvestmentKind.PASSIVE, 0, day, "")
        investments.saveInvestment(null, "B", InvestmentKind.PASSIVE, 10_001, day, "")
        assertTrue(ledger.state.investments.isEmpty())
    }

    @Test fun `editing an archived investment leaves it archived`() {
        investments.saveInvestment("fund", "Fund", InvestmentKind.PASSIVE, 10_000, day, "")
        investments.setInvestmentArchived("fund", true)
        investments.saveInvestment("fund", "World fund", InvestmentKind.PASSIVE, 10_000, day, "")
        assertTrue(ledger.state.investments.single().let { it.archived && it.name == "World fund" })
    }

    @Test fun `money between the user and an investment names the personal account`() {
        entry(InvestmentEntryType.CONTRIBUTION)
        assertTrue(ledger.state.investmentEntries.isEmpty())
        entry(InvestmentEntryType.CONTRIBUTION, personal = DEFAULT_BANK_ACCOUNT_ID)
        assertEquals("an empty category takes the name of the type", InvestmentEntryType.CONTRIBUTION.label, ledger.state.investmentEntries.single().category)
    }

    @Test fun `a business transfer needs two different business accounts`() {
        entry(InvestmentEntryType.BUSINESS_TRANSFER, from = "a", to = "a")
        assertTrue(ledger.state.investmentEntries.isEmpty())
        entry(InvestmentEntryType.BUSINESS_TRANSFER, from = "a", to = "b")
        assertEquals(1, ledger.state.investmentEntries.size)
    }

    @Test fun `deleting an investment deletes everything in it, the investment last`() {
        investments.saveInvestment("fund", "Fund", InvestmentKind.PASSIVE, 10_000, day, "")
        entry(InvestmentEntryType.CONTRIBUTION, personal = DEFAULT_BANK_ACCOUNT_ID)
        investments.saveInvestmentValuation("v", "fund", 52_000, day, "")
        ledger.operations.clear()
        investments.deleteInvestment("fund")
        assertEquals(listOf("DELETE INVESTMENT_ENTRY", "DELETE INVESTMENT_VALUATION", "DELETE INVESTMENT"), ledger.synced)
        assertTrue(ledger.state.investmentEntries.isEmpty() && ledger.state.investmentValuations.isEmpty() && ledger.state.investments.isEmpty())
    }

    @Test fun `money from an account in another currency needs the amount that left it`() {
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts + FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
        fun put(real: Long?) = investments.saveInvestmentEntry("e", "fund", InvestmentEntryType.CONTRIBUTION, 50_000, "", "inr", null, null, 0, 0, "", day, "", accountAmountMinor = real)
        put(null)
        assertTrue(ledger.state.investmentEntries.isEmpty())
        put(4_512_500)
        assertEquals(4_512_500L, ledger.state.investmentEntries.single().accountAmountMinor)
    }
}
