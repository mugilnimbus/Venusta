package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.UnpaidInterest
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class LoanBalanceTest {
    private val start = LocalDate.of(2026, 1, 1)
    private val loan = Loan("l", "Bank", LoanDirection.BORROWED, 100_000, "bank", start.toEpochDay(), annualInterestBps = 1_000)
    private fun payment(id: String, day: LocalDate, principal: Long, interest: Long) = LoanPayment(id, "l", principal + interest, principal, interest, "bank", day.toEpochDay())
    private fun state(loan: Loan = this.loan, vararg payments: LoanPayment) = FinanceState(loans = listOf(loan), loanPayments = payments.toList())

    @Test fun `only the principal of a payment reduces what is owed, from its day`() {
        val state = state(loan, payment("p", start.plusDays(30), 9_000, 1_000))
        assertEquals(100_000L, loanOutstandingPrincipal(loan, state, start.plusDays(29)))
        assertEquals(91_000L, loanOutstandingPrincipal(loan, state, start.plusDays(30)))
    }

    @Test fun `interest grows by the day and a payment takes off what it paid`() {
        assertEquals(1_000L, loanAccruedInterest(loan, state(), start.plusDays(36)).let { (it + 50) / 100 * 100 })
        val state = state(loan, payment("p", start.plusDays(73), 0, 1_500))
        // 73 days are a fifth of a year: 10 percent of 1,000.00 is 20.00 by then.
        assertEquals(500L, loanAccruedInterest(loan, state, start.plusDays(73)))
        assertEquals(100_500L, loanBalanceWithAccruedInterest(loan, state, start.plusDays(73)))
    }

    @Test fun `the balance from the lender replaces the calculated one on its day`() {
        val told = loan.copy(reconciledBalanceMinor = 80_000, reconciledEpochDay = start.plusDays(40).toEpochDay())
        val state = state(told, payment("before", start.plusDays(10), 5_000, 0), payment("after", start.plusDays(50), 6_000, 0))
        assertEquals(95_000L, loanOutstandingPrincipal(told, state, start.plusDays(39)))
        assertEquals(80_000L, loanBalanceWithAccruedInterest(told, state, start.plusDays(40)))
        assertEquals(74_000L, loanOutstandingPrincipal(told, state, start.plusDays(50)))
    }

    @Test fun `the day count decides the interest of a month`() {
        val month = start.plusMonths(1)
        fun interest(count: LoanDayCount) = loan.copy(principalMinor = 1_000_000, annualInterestBps = 600, dayCount = count).let { loanAccruedInterest(it, state(it), month) }
        assertEquals(5_000L, interest(LoanDayCount.EQUAL_MONTHS))
        assertEquals(5_096L, interest(LoanDayCount.ACTUAL_365))
        assertEquals(5_167L, interest(LoanDayCount.ACTUAL_360))
    }

    @Test fun `unpaid interest is kept apart or becomes part of the loan`() {
        val monthly = loan.copy(principalMinor = 1_000_000, annualInterestBps = 600, dayCount = LoanDayCount.EQUAL_MONTHS, planType = LoanPlanType.EMI, termMonths = 12)
        val twoMonths = start.plusMonths(2)
        assertEquals(1_010_000L, loanBalanceWithAccruedInterest(monthly, state(monthly), twoMonths))
        val added = monthly.copy(unpaidInterest = UnpaidInterest.ADDED)
        assertEquals(1_010_025L, loanBalanceWithAccruedInterest(added, state(added), twoMonths))
    }

    @Test fun `a running account follows the money in both directions`() {
        val friend = loan.copy(direction = LoanDirection.LENT, principalMinor = 5_000, annualInterestBps = 0, planType = LoanPlanType.OPEN)
        val gaveMore = payment("more", start.plusDays(1), 3_000, 0).copy(kind = LoanEntryKind.ADVANCE)
        val gotBack = payment("back", start.plusDays(2), 6_000, 0)
        assertEquals(LoanStanding(8_000, LoanDirection.LENT), loanStanding(friend, state(friend, gaveMore), start.plusDays(2)))
        assertEquals(LoanStanding(2_000, LoanDirection.LENT), loanStanding(friend, state(friend, gaveMore, gotBack), start.plusDays(2)))
        val tooMuch = payment("again", start.plusDays(3), 2_500, 0)
        assertEquals(LoanStanding(500, LoanDirection.BORROWED), loanStanding(friend, state(friend, gaveMore, gotBack, tooMuch), start.plusDays(3)))
    }

    @Test fun `the statement of a loan ends at what is owed`() {
        val withFee = loan.copy(fees = listOf(LoanFee("f", start.plusDays(1).toEpochDay(), 5_000)))
        val state = state(withFee, payment("p", start.plusDays(30), 9_000, 1_000))
        val lines = loanStatement(PersonalBook(state), withFee)
        assertEquals(listOf(RecordKind.LOAN, RecordKind.LOAN_FEE, RecordKind.LOAN_PAYMENT), lines.map { it.entry.record.kind })
        assertEquals(listOf(100_000L, 5_000L, -9_000L), lines.map { it.changeMinor })
        assertEquals(listOf(100_000L, 105_000L, 96_000L), lines.map { it.owedMinor })
        assertEquals(loanOutstandingPrincipal(withFee, state), lines.last().owedMinor)
    }
}
