package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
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

    @Test fun `money lent is counted the same way`() {
        val lent = loan.copy(direction = LoanDirection.LENT)
        assertEquals(91_000L, loanOutstandingPrincipal(lent, state(lent, payment("p", start.plusDays(5), 9_000, 0))))
    }

    @Test fun `paying more than was owed leaves nothing owed`() {
        assertEquals(0L, loanOutstandingPrincipal(loan, state(loan, payment("p", start, 120_000, 0))))
    }
}
