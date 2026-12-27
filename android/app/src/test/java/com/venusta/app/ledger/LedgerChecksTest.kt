package com.venusta.app.ledger

import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.MonthLock
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerChecksTest {
    private val start = LocalDate.of(2026, 3, 1)
    private val bank = FinancialAccount("acc-b", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())
    private fun spend(id: String, day: LocalDate, minor: Long) = Transaction(id, minor, TransactionType.EXPENSE, "Food", "acc-b", day.toEpochDay())
    private val state = FinanceState(financialAccounts = listOf(bank), transactions = listOf(spend("t1", start.plusDays(4), 15_000)))
    private val locked = state.copy(monthLocks = listOf(MonthLock("l-03", "2026-03")))

    @Test fun `a check shows the difference and changes nothing`() {
        val check = BalanceCheck("c1", "acc-b", start.plusDays(10).toEpochDay(), 84_000)
        val withCheck = state.copy(balanceChecks = listOf(check))
        val result = balanceCheckResult(PersonalBook(withCheck), check)
        assertEquals(85_000L, result.appMinor)
        assertEquals(-1_000L, result.differenceMinor)
        assertEquals(PersonalBook(state).balance("acc-b", start.plusDays(10)), PersonalBook(withCheck).balance("acc-b", start.plusDays(10)))
    }

    @Test fun `an agreeing check agrees`() {
        val check = BalanceCheck("c1", "acc-b", start.plusDays(10).toEpochDay(), 85_000)
        assertTrue(balanceCheckResult(PersonalBook(state), check).agrees)
    }

    @Test fun `moving the start earlier keeps the balance and older entries then set the opening from the check`() {
        val earlier = start.minusMonths(2)
        val moved = moveTrackingStart(state, "acc-b", earlier, "c-start")!!
        val check = moved.balanceChecks.single()
        assertEquals(start.toEpochDay(), check.epochDay)
        assertEquals(100_000L, check.statedMinor)
        // The user enters older history, then takes the opening from the check: the balance today does not change.
        val withHistory = moved.copy(transactions = moved.transactions + spend("t0", earlier.plusDays(3), 30_000))
        val fixed = openingFromCheck(withHistory, check)!!
        assertEquals(130_000L, fixed.financialAccounts.single().openingBalanceMinor)
        assertTrue(balanceCheckResult(PersonalBook(fixed), check).agrees)
        assertEquals(PersonalBook(state).balance("acc-b", start.plusDays(20)), PersonalBook(fixed).balance("acc-b", start.plusDays(20)))
    }

    @Test fun `the start only moves earlier and an opening is never negative`() {
        assertNull(moveTrackingStart(state, "acc-b", start.plusDays(1), "c"))
        val check = BalanceCheck("c", "acc-b", start.plusDays(10).toEpochDay(), -1)
        assertNull(openingFromCheck(state, check.copy(statedMinor = -200_000)))
        assertNull(openingFromCheck(state, check.copy(epochDay = start.minusDays(1).toEpochDay())))
    }

    @Test fun `a locked month refuses new edited and deleted entries`() {
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = locked.transactions + spend("t2", start.plusDays(6), 1))))
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = listOf(locked.transactions.single().copy(amountMinor = 1)))))
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = emptyList())))
        // Moving an entry out of the locked month is an edit in it, so it is refused too.
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = listOf(locked.transactions.single().copy(epochDay = start.plusMonths(1).toEpochDay())))))
    }

    @Test fun `other months locks checks and renames stay free`() {
        assertNull(lockedMonthChange(locked, locked.copy(transactions = locked.transactions + spend("t4", start.plusMonths(1), 1))))
        assertNull(lockedMonthChange(locked, locked.copy(monthLocks = emptyList())))
        assertNull(lockedMonthChange(locked, locked.copy(balanceChecks = listOf(BalanceCheck("c", "acc-b", start.plusDays(3).toEpochDay(), 1)))))
        assertNull(lockedMonthChange(locked, locked.copy(financialAccounts = listOf(bank.copy(name = "Main bank")))))
        assertNotNull(lockedMonthChange(locked, locked.copy(financialAccounts = listOf(bank.copy(openingBalanceMinor = 1)))))
    }
}
