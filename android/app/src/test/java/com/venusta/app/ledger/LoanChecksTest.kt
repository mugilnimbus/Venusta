package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.LoanRateChange
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LoanChecksTest {
    private val start = LocalDate.of(2026, 1, 1).toEpochDay()
    private val loan = Loan("l", "Bank", LoanDirection.BORROWED, 200_000, "bank", start, planType = LoanPlanType.EMI, annualInterestBps = 2_000, termMonths = 24, dayCount = LoanDayCount.EQUAL_MONTHS)

    @Test fun `terms that no lender could mean have a problem`() {
        assertNull(loanProblem(loan))
        listOf(
            loan.copy(counterparty = " "), loan.copy(principalMinor = 0), loan.copy(termMonths = 0), loan.copy(firstDueEpochDay = start - 1),
            loan.copy(planType = LoanPlanType.MONTHLY), loan.copy(planType = LoanPlanType.CUSTOM), loan.copy(planType = LoanPlanType.BALLOON),
            loan.copy(planType = LoanPlanType.BALLOON, balloonMinor = 200_000), loan.copy(purpose = LoanPurpose.VEHICLE, direction = LoanDirection.LENT),
            loan.copy(fees = listOf(LoanFee("f", start, 0))), loan.copy(rateChanges = List(2) { LoanRateChange(start + 40, 900) }),
            loan.copy(interestBasis = LoanInterestBasis.FLAT, rateChanges = listOf(LoanRateChange(start + 40, 900))),
            loan.copy(planType = LoanPlanType.OPEN)
        ).forEach { assertNotNull("$it", loanProblem(it)) }
    }

    @Test fun `a payment must cover the interest of a month`() {
        // 20 percent of 2,000.00 is 33.33 a month.
        assertEquals(3_334L, smallestLoanPayment(loan.copy(monthlyPaymentMinor = 3_333)))
        assertNull(smallestLoanPayment(loan.copy(monthlyPaymentMinor = 3_334)))
        assertNull("Venusta calculates a payment that works", smallestLoanPayment(loan))
        val dearer = LoanRateChange(start + 40, 4_000, monthlyPaymentMinor = 5_000)
        assertEquals("a new rate needs a new payment", 6_668L, smallestLoanPayment(loan.copy(monthlyPaymentMinor = 5_000, rateChanges = listOf(dearer))))
    }

    @Test fun `an old loan with a low payment can still be edited`() {
        val saved = loan.copy(monthlyPaymentMinor = 3_000)
        assertNull(smallestLoanPayment(saved.copy(note = "renamed"), saved))
    }

    @Test fun `a friend has one running account for each currency`() {
        val friend = loan.copy(counterparty = "Asha", planType = LoanPlanType.OPEN, annualInterestBps = 0)
        val state = FinanceState(loans = listOf(loan.copy(id = "formal", counterparty = "Asha"), friend))
        assertEquals("l", runningAccount(state, " asha ", "EUR")?.id)
        assertNull(runningAccount(state, "Asha", "INR"))
        assertNull(runningAccount(state, "Ben", "EUR"))
    }
}
