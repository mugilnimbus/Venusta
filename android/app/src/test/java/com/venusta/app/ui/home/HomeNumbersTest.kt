package com.venusta.app.ui.home

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.HomePanelPreferences
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNumbersTest {
    private val today = LocalDate.of(2026, 5, 20)
    private fun spend(id: String, day: LocalDate, minor: Long, category: String = "Food", account: String = "bank", type: TransactionType = TransactionType.EXPENSE) =
        Transaction(id, minor, type, category, account, day.toEpochDay())
    private val ledger = FinanceState(
        financialAccounts = listOf(
            FinancialAccount("bank", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000),
            FinancialAccount("card", "Visa", FinancialAccountType.CREDIT_CARD),
            FinancialAccount("old", "Old bank", FinancialAccountType.BANK, active = false)
        ),
        transactions = listOf(
            spend("today", today, 1_000), spend("this month", today.minusDays(5), 2_000, "Transport"), spend("last month", today.minusMonths(1), 4_000),
            spend("by card", today, 500, account = "card"), spend("pay", today.minusDays(2), 50_000, "Salary", type = TransactionType.INCOME)
        ),
        scheduledPayments = listOf(ScheduledPayment("rent", "Rent", 70_000, "Housing", "bank", today.plusDays(1).toEpochDay()))
    )
    private val numbers = HomeNumbers(ledger, today)

    @Test fun `spending is counted for today, this month and in total`() {
        assertEquals(1_500L, numbers.spentToday)
        assertEquals(3_500L, numbers.spentThisCycle)
        assertEquals(listOf("Food" to 5_500L, "Transport" to 2_000L), numbers.categories.map { it.category to it.amount })
        assertEquals(50_000L, numbers.totalIncome)
    }

    @Test fun `the month starts on the day the user chose`() {
        assertEquals(1_500L, HomeNumbers(ledger.copy(monthStartDay = 18), today).spentThisCycle)
    }

    @Test fun `card debt is shown apart from available money`() {
        assertEquals(mapOf("bank" to 143_000L), numbers.availableByAccount)
        assertEquals(setOf("card"), numbers.owedByAccount.keys)
        assertEquals(500L, kotlin.math.abs(numbers.owedByAccount.getValue("card")))
        assertEquals(142_500L, numbers.netWorth)
    }

    @Test fun `an archived account shows only while it holds money`() {
        val withMoney = ledger.copy(financialAccounts = ledger.financialAccounts.map { if (it.id == "old") it.copy(openingBalanceMinor = 300) else it })
        assertTrue("old" in HomeNumbers(withMoney, today).availableByAccount)
    }

    @Test fun `payments of a hidden section are not announced`() {
        assertEquals(70_000L, numbers.tomorrowOutgoing)
        assertEquals(0L, HomeNumbers(ledger.copy(homePanels = HomePanelPreferences(showSubscriptions = false)), today).tomorrowOutgoing)
    }
}
