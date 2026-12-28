package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanRateChange
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every plan of a loan of 10,000.00 at 6 percent for 12 months, with months of equal length. */
class LoanPlanTest {
    private val start = LocalDate.of(2026, 1, 1)
    private val loan = Loan(
        "l", "Bank", LoanDirection.BORROWED, 1_000_000, "bank", start.toEpochDay(), planType = LoanPlanType.EMI, annualInterestBps = 600,
        termMonths = 12, firstDueEpochDay = start.plusMonths(1).toEpochDay(), dayCount = LoanDayCount.EQUAL_MONTHS
    )
    private fun amounts(loan: Loan) = agreedLoanPlan(loan).map { it.payment.amountMinor }
    private fun interest(loan: Loan) = agreedLoanPlan(loan).sumOf { it.payment.interestMinor }

    @Test fun `an EMI is the same every month and repays the whole loan`() {
        assertEquals(List(11) { 86_066L } + 86_070L, amounts(loan))
        assertEquals(32_796L, interest(loan))
        assertEquals(0L, agreedLoanPlan(loan).last().leftMinor)
        assertEquals(1_000_000L, agreedLoanPlan(loan).sumOf { it.payment.principalMinor })
    }

    @Test fun `equal principal starts higher and falls`() {
        val equal = loan.copy(planType = LoanPlanType.EQUAL_PRINCIPAL)
        assertEquals(88_333L, amounts(equal).first())
        assertEquals(83_754L, amounts(equal).last())
        assertEquals(32_500L, interest(equal))
    }

    @Test fun `interest-only pays the loan back at the end`() {
        assertEquals(List(11) { 5_000L } + 1_005_000L, amounts(loan.copy(planType = LoanPlanType.INTEREST_ONLY)))
    }

    @Test fun `a balloon leaves the agreed amount for the last date`() {
        val balloon = loan.copy(planType = LoanPlanType.BALLOON, balloonMinor = 400_000)
        assertEquals(List(11) { 53_640L } + 453_639L, amounts(balloon))
        assertEquals(43_679L, interest(balloon))
    }

    @Test fun `a flat rate counts interest on the first amount`() {
        val flat = loan.copy(interestBasis = LoanInterestBasis.FLAT)
        assertEquals(List(11) { 88_333L } + 88_337L, amounts(flat))
        assertEquals(60_000L, interest(flat))
    }

    @Test fun `a new rate changes the payment and keeps the last date`() {
        val changed = loan.copy(rateChanges = listOf(LoanRateChange(start.plusMonths(6).toEpochDay(), 900)))
        assertEquals(List(6) { 86_066L } + List(5) { 86_815L }, amounts(changed).take(11))
        assertEquals(agreedLoanPlan(loan).last().date, agreedLoanPlan(changed).last().date)
        assertEquals(0L, agreedLoanPlan(changed).last().leftMinor)
    }

    @Test fun `the months follow from the payment`() {
        val card = loan.copy(principalMinor = 200_000, annualInterestBps = 2_000, planType = LoanPlanType.MONTHLY, monthlyPaymentMinor = 10_000)
        assertEquals(25, monthsToRepay(card))
        assertNull("the interest alone is 33.33 a month", monthsToRepay(card.copy(monthlyPaymentMinor = 3_000)))
    }

    @Test fun `the plan shows what was paid and then what is left`() {
        val payment = LoanPayment("p", "l", 86_066, 81_066, 5_000, "bank", start.plusMonths(1).toEpochDay(), scheduledDueEpochDay = start.plusMonths(1).toEpochDay())
        val rows = loanPlan(loan, FinanceState(loans = listOf(loan), loanPayments = listOf(payment)))
        assertEquals(12, rows.size)
        assertEquals(listOf(true) + List(11) { false }, rows.map { it.paid })
        assertEquals(918_934L, rows.first().leftMinor)
        assertEquals(agreedLoanPlan(loan).last().payment, rows.last().payment)
    }

    @Test fun `a payment covers the interest first`() {
        val state = FinanceState(loans = listOf(loan))
        assertEquals(ProposedLoanPayment(15_000, 5_000), splitLoanPayment(loan, state, 20_000, start.plusMonths(1)))
        assertEquals(ProposedLoanPayment(0, 3_000), splitLoanPayment(loan, state, 3_000, start.plusMonths(1)))
    }

    @Test fun `a running account has no dates, and its money is never interest`() {
        val friend = loan.copy(planType = LoanPlanType.OPEN, annualInterestBps = 0)
        val state = FinanceState(loans = listOf(friend))
        assertTrue(loanScheduleDates(friend).isEmpty())
        assertNull(nextLoanDue(friend, state))
        assertEquals(ProposedLoanPayment(2_000_000, 0), splitLoanPayment(friend, state, 2_000_000, start))
    }
}
