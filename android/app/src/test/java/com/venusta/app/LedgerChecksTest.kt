package com.venusta.app

import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.MonthLock
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LedgerChecksTest {
    private val start = LocalDate.of(2026, 3, 1)
    private val bank = FinancialAccount("acc-b", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())
    private fun spend(id: String, day: LocalDate, minor: Long) = Transaction(id, minor, TransactionType.EXPENSE, "Food", "acc-b", day.toEpochDay())
    private val state = FinanceState(financialAccounts = listOf(bank), transactions = listOf(spend("t1", start.plusDays(4), 15_000)))

    // ---------------------------------------------------------------- M-09 balance checks

    @Test
    fun aCheckShowsTheDifferenceAndChangesNothing() {
        val check = BalanceCheck("c1", "acc-b", start.plusDays(10).toEpochDay(), 84_000)
        val withCheck = state.copy(balanceChecks = listOf(check))
        val result = balanceCheckResult(withCheck, check)
        assertEquals(85_000L, result.appMinor)
        assertEquals(-1_000L, result.differenceMinor)
        assertEquals(accountBalances(state, start.plusDays(10)), accountBalances(withCheck, start.plusDays(10)))
        assertEquals(ledgerConversion(state).transactions.size, ledgerConversion(withCheck).transactions.size)
    }

    @Test
    fun anAgreeingCheckAgrees() {
        val check = BalanceCheck("c1", "acc-b", start.plusDays(10).toEpochDay(), 85_000)
        assertTrue(balanceCheckResult(state, check).agrees)
    }

    // ---------------------------------------------------------------- M-06 tracking start

    @Test
    fun movingTheStartEarlierKeepsTheBalanceAndOlderEntriesThenSetTheOpeningFromTheCheck() {
        val earlier = start.minusMonths(2)
        val moved = moveTrackingStart(state, "acc-b", earlier, "c-start")!!
        val check = moved.balanceChecks.single()
        assertEquals(start.toEpochDay(), check.epochDay)
        assertEquals(100_000L, check.statedMinor)
        // The user enters older history, then takes the opening from the check: the balance today does not change.
        val withHistory = moved.copy(transactions = moved.transactions + spend("t0", earlier.plusDays(3), 30_000))
        val fixed = openingFromCheck(withHistory, check)!!
        assertEquals(130_000L, fixed.financialAccounts.single().openingBalanceMinor)
        assertTrue(balanceCheckResult(fixed, check).agrees)
        assertEquals(accountBalances(state, start.plusDays(20))["acc-b"], accountBalances(fixed, start.plusDays(20))["acc-b"])
    }

    @Test
    fun theStartOnlyMovesEarlierAndAnOpeningIsNeverNegative() {
        assertNull(moveTrackingStart(state, "acc-b", start.plusDays(1), "c"))
        val check = BalanceCheck("c", "acc-b", start.plusDays(10).toEpochDay(), -1)
        assertNull(openingFromCheck(state, check.copy(statedMinor = -200_000)))
        assertNull(openingFromCheck(state, check.copy(epochDay = start.minusDays(1).toEpochDay())))
    }

    // ---------------------------------------------------------------- M-14 month lock

    private val locked = state.copy(monthLocks = listOf(MonthLock("l-03", "2026-03")))

    @Test
    fun aLockedMonthRefusesNewEditedAndDeletedEntries() {
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = locked.transactions + spend("t2", start.plusDays(6), 1))))
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = listOf(locked.transactions.single().copy(amountMinor = 1)))))
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = emptyList())))
        // Moving an entry out of the locked month is an edit in it, so it is refused too.
        assertNotNull(lockedMonthChange(locked, locked.copy(transactions = listOf(locked.transactions.single().copy(epochDay = start.plusMonths(1).toEpochDay())))))
    }

    @Test
    fun otherMonthsLocksChecksAndRenamesStayFree() {
        assertNull(lockedMonthChange(locked, locked.copy(transactions = locked.transactions + spend("t4", start.plusMonths(1), 1))))
        assertNull(lockedMonthChange(locked, locked.copy(monthLocks = emptyList())))
        assertNull(lockedMonthChange(locked, locked.copy(balanceChecks = listOf(BalanceCheck("c", "acc-b", start.plusDays(3).toEpochDay(), 1)))))
        assertNull(lockedMonthChange(locked, locked.copy(financialAccounts = listOf(bank.copy(name = "Main bank")))))
        assertNotNull(lockedMonthChange(locked, locked.copy(financialAccounts = listOf(bank.copy(openingBalanceMinor = 1)))))
    }

    @Test
    fun diffEncodesOnlyChangedRecords() {
        val after = state.copy(transactions = state.transactions + spend("t9", start, 5))
        assertEquals(listOf("t9"), LedgerRecords.diff(state, after).map { it.id })
        assertTrue(LedgerRecords.diff(state, state.copy()).isEmpty())
    }

    // ---------------------------------------------------------------- Issue #34 monthly statement

    @Test
    fun aStatementGoesFromTheBalanceBeforeThroughTheEntriesToTheBalanceAfter() {
        val april = state.copy(transactions = state.transactions + spend("t-apr", start.plusMonths(1).plusDays(2), 5_000))
        val march = accountStatement(april, "acc-b", java.time.YearMonth.of(2026, 3))!!
        assertEquals(0L, march.openingMinor)
        assertEquals(listOf(100_000L, -15_000L), march.lines.map { it.changeMinor })
        assertEquals(85_000L, march.closingMinor)
        val next = accountStatement(april, "acc-b", java.time.YearMonth.of(2026, 4))!!
        assertEquals(march.closingMinor, next.openingMinor)
        assertEquals(80_000L, next.closingMinor)
        assertEquals(accountBalances(april, start.plusMonths(1).plusDays(29))["acc-b"], next.closingMinor)
        assertNull(accountStatement(april, "missing", java.time.YearMonth.of(2026, 4)))
    }
}
