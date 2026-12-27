package com.venusta.app.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ledgers from earlier versions of the app keep their meaning when they are read. */
class LedgerUpgradeTest {
    private fun entry(account: String, lines: List<TransactionLineItem> = emptyList()) = Transaction("t", 1_000, TransactionType.EXPENSE, "Food", account, 20_000, lineItems = lines)

    @Test fun `an account name becomes the account`() {
        val upgraded = normalizeFinanceState(FinanceState(schemaVersion = 1, transactions = listOf(entry(" bank "))))
        assertEquals(DEFAULT_BANK_ACCOUNT_ID, upgraded.transactions.single().account)
        assertEquals(3, upgraded.schemaVersion)
    }

    @Test fun `an unknown account name becomes an account of the right type`() {
        val upgraded = normalizeFinanceState(FinanceState(transactions = listOf(entry("Holiday savings"))))
        val account = upgraded.financialAccounts.single { it.name == "Holiday savings" }
        assertEquals(FinancialAccountType.SAVINGS, account.type)
        assertEquals(account.id, upgraded.transactions.single().account)
    }

    @Test fun `the account of a friend does not become an account of the user`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Asha"), expenses = listOf(SharedExpense("e", "Taxi", 500, "Asha", listOf("You"), 1, account = "theirs")))
        assertEquals(FinanceState().financialAccounts, normalizeFinanceState(FinanceState(groups = listOf(group))).financialAccounts)
    }

    @Test fun `the last paid date of a schedule becomes all paid dates`() {
        val start = LocalDate.of(2026, 1, 31)
        val rent = ScheduledPayment("r", "Rent", 100, "Housing", DEFAULT_BANK_ACCOUNT_ID, start.toEpochDay(), lastCompletedDueEpochDay = start.plusMonths(2).toEpochDay())
        val upgraded = normalizeFinanceState(FinanceState(scheduledPayments = listOf(rent))).scheduledPayments.single()
        assertEquals((0L..2L).map { start.plusMonths(it).toEpochDay() }, upgraded.completedDueEpochDays)
    }

    @Test fun `item rows that do not add up are left out`() {
        val upgraded = normalizeFinanceState(FinanceState(transactions = listOf(entry("Bank", listOf(TransactionLineItem("a", "Bread", 900, "Food"))))))
        assertTrue(upgraded.transactions.single().lineItems.isEmpty())
    }

    @Test fun `the interest of a loan payment makes up the exact total`() {
        val payment = balanceLoanPaymentComponents(LoanPayment("p", "l", amountMinor = 11_035, principalMinor = 9_652, interestMinor = 1_384, account = "Bank", epochDay = 0))
        assertEquals(9_652L to 1_383L, payment.principalMinor to payment.interestMinor)
    }

    @Test fun `an upgraded ledger does not change again`() {
        val once = normalizeFinanceState(FinanceState(schemaVersion = 1, transactions = listOf(entry("Holiday savings"))))
        assertEquals(once, normalizeFinanceState(once))
    }

    @Test fun `a ledger from a newer app is refused`() {
        assertThrows(IllegalArgumentException::class.java) { normalizeFinanceState(FinanceState(schemaVersion = 4)) }
    }
}
