package com.venusta.app.edits

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.accountBalances
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountEditsTest {
    private val start = LocalDate.of(2026, 3, 1)
    private val ledger = MemoryLedger(FinanceState(
        financialAccounts = listOf(FinancialAccount("bank", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())),
        transactions = listOf(Transaction("t", 15_000, TransactionType.EXPENSE, "Food", "bank", start.plusDays(4).toEpochDay()))
    ))
    private val accounts = AccountEdits(ledger)
    private fun account(id: String) = ledger.state.financialAccounts.first { it.id == id }

    @Test fun `two accounts never have the same name`() {
        accounts.saveFinancialAccount("second", "bank", FinancialAccountType.SAVINGS)
        assertEquals(1, ledger.state.financialAccounts.size)
    }

    @Test fun `a credit card is debt and never available cash`() {
        accounts.saveFinancialAccount("card", "Visa", FinancialAccountType.CREDIT_CARD, liquidity = AccountLiquidity.LIQUID)
        assertEquals(AccountLiquidity.NON_LIQUID, account("card").liquidity)
    }

    @Test fun `only another real currency is stored on the account`() {
        accounts.saveFinancialAccount("eur", "Euro", FinancialAccountType.BANK, currencyCode = ledger.state.currencyCode)
        accounts.saveFinancialAccount("inr", "Rupee", FinancialAccountType.BANK, currencyCode = "inr")
        accounts.saveFinancialAccount("bad", "Nowhere", FinancialAccountType.BANK, currencyCode = "QQQ")
        assertEquals(mapOf("eur" to null, "inr" to "INR"), ledger.state.financialAccounts.filter { it.id != "bank" }.associate { it.id to it.currencyCode }.toSortedMap())
    }

    @Test fun `the last active account stays active`() {
        accounts.setFinancialAccountActive("bank", false)
        assertTrue(account("bank").active)
        accounts.saveFinancialAccount("cash", "Purse", FinancialAccountType.CASH)
        accounts.setFinancialAccountActive("bank", false)
        assertFalse(account("bank").active)
    }

    @Test fun `the opening balance can follow a balance check`() {
        val check = BalanceCheck("c", "bank", start.plusDays(10).toEpochDay(), 90_000)
        assertTrue(accounts.setOpeningFromCheck(check))
        assertEquals(90_000L, accountBalances(ledger.state, start.plusDays(10)).getValue("bank"))
    }

    @Test fun `an earlier tracking start keeps the old balance as a check`() {
        assertTrue(accounts.moveTrackingStart("bank", start.minusMonths(1)))
        assertEquals(start.minusMonths(1).toEpochDay(), account("bank").openingEpochDay)
        assertEquals(1, ledger.state.balanceChecks.size)
        assertEquals(listOf("UPSERT FINANCIAL_ACCOUNT", "UPSERT BALANCE_CHECK"), ledger.synced)
    }

    @Test fun `a month is locked once and can be unlocked`() {
        val march = YearMonth.of(2026, 3)
        accounts.lockMonth(march); accounts.lockMonth(march)
        assertEquals(listOf("2026-03"), ledger.state.monthLocks.map { it.month })
        accounts.unlockMonth(march)
        assertTrue(ledger.state.monthLocks.isEmpty())
        assertEquals(listOf("UPSERT MONTH_LOCK", "DELETE MONTH_LOCK"), ledger.synced)
    }

    @Test fun `an exchange rate needs two real currencies and a number`() {
        assertFalse(accounts.saveExchangeRate(start, "EUR", "EUR", "1"))
        assertFalse(accounts.saveExchangeRate(start, "EUR", "QQQ", "90"))
        assertFalse(accounts.saveExchangeRate(start, "EUR", "INR", "many"))
        assertTrue(accounts.saveExchangeRate(start, "eur", "inr", "90.25"))
        assertEquals("EUR INR 90.25", ledger.state.exchangeRates.single().let { "${it.base} ${it.quote} ${it.rate}" })
    }
}
