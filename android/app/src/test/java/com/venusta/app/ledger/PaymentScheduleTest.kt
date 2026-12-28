package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentScheduleTest {
    private val jan1 = LocalDate.of(2026, 1, 1)
    private val paid = ScheduledPayment(
        "s", "Rent", 100_00, "Housing", "bank", jan1.toEpochDay(), 1, ScheduleIntervalUnit.MONTHS,
        completedDueEpochDays = listOf(jan1, jan1.plusMonths(1), jan1.plusMonths(2)).map { it.toEpochDay() },
        lastCompletedDueEpochDay = jan1.plusMonths(2).toEpochDay()
    )
    private val today = LocalDate.of(2026, 8, 16)
    private fun oldEmi(
        treatment: LoanCashTreatment = LoanCashTreatment.LIABILITY_ONLY,
        cashMinor: Long = 0,
        reconciledMinor: Long? = 93_017
    ) = Loan(
        id = "old-emi", counterparty = "Bank", direction = LoanDirection.BORROWED,
        principalMinor = 400_000, account = "Bank", startEpochDay = LocalDate.of(2025, 2, 1).toEpochDay(),
        planType = LoanPlanType.EMI, annualInterestBps = 840, termMonths = 23, dueDay = 1,
        monthlyPaymentMinor = 18_879, firstDueEpochDay = LocalDate.of(2025, 3, 1).toEpochDay(),
        cashTreatment = treatment, initialCashImpactMinor = cashMinor,
        reconciledBalanceMinor = reconciledMinor, reconciledEpochDay = reconciledMinor?.let { today.toEpochDay() }
    )
    private val bankId = "11111111-1111-4111-8111-111111111111"

    @Test fun `custom monthly cycle uses previous month before reset day`() {
        val cycle = monthlyCycle(LocalDate.of(2026, 8, 10), 15)
        assertEquals(LocalDate.of(2026, 7, 15), cycle.start)
        assertEquals(LocalDate.of(2026, 8, 14), cycle.endInclusive)
    }

    @Test fun `month end cycle clamps safely for short months`() {
        val cycle = monthlyCycle(LocalDate.of(2027, 2, 28), 31)
        assertEquals(LocalDate.of(2027, 2, 28), cycle.start)
        assertEquals(LocalDate.of(2027, 3, 30), cycle.endInclusive)
    }

    @Test fun `confirmed past emis reduce current outstanding`() {
        val start = LocalDate.of(2025, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 120_000, account = "Bank", startEpochDay = start.toEpochDay(),
            planType = LoanPlanType.EMI, annualInterestBps = 600, termMonths = 24,
            firstDueEpochDay = start.plusMonths(1).toEpochDay()
        )
        val payments = historicalLoanPayments(loan, 12, LocalDate.of(2026, 1, 2))
        val state = FinanceState(loans = listOf(loan), loanPayments = payments)

        assertEquals(12, payments.size)
        assertTrue(loanOutstandingPrincipal(loan, state) in 50_000L..70_000L)
        assertEquals(start.plusMonths(13), nextLoanDue(loan, state))
    }

    @Test fun `quarterly schedule advances from last completed due date`() {
        val first = LocalDate.of(2026, 1, 5)
        val payment = ScheduledPayment(
            id = "sub", title = "Insurance", amountMinor = 9_000, category = "Bills", account = "Bank",
            startEpochDay = first.toEpochDay(), intervalCount = 3, intervalUnit = ScheduleIntervalUnit.MONTHS,
            lastCompletedDueEpochDay = first.toEpochDay()
        )
        assertEquals(LocalDate.of(2026, 4, 5), nextScheduledDue(payment))
    }

    @Test fun `month end schedule keeps original day anchor`() {
        val start = LocalDate.of(2026, 1, 31)
        val afterFebruary = ScheduledPayment(
            id = "sub", title = "Rent", amountMinor = 100, category = "Bills", account = "Bank",
            startEpochDay = start.toEpochDay(), intervalUnit = ScheduleIntervalUnit.MONTHS,
            lastCompletedDueEpochDay = LocalDate.of(2026, 2, 28).toEpochDay()
        )
        assertEquals(LocalDate.of(2026, 3, 31), nextScheduledDue(afterFebruary))
    }

    @Test fun `moving the start date keeps paid months paid`() {
        val edited = rebaseScheduledCompletions(paid, paid.copy(startEpochDay = LocalDate.of(2026, 1, 5).toEpochDay(), completedDueEpochDays = emptyList(), lastCompletedDueEpochDay = null))
        assertEquals(LocalDate.of(2026, 4, 5), nextScheduledDue(edited))
    }

    @Test fun `keeping the timing keeps the exact paid dates`() {
        val edited = rebaseScheduledCompletions(paid, paid.copy(title = "Flat rent", completedDueEpochDays = emptyList(), lastCompletedDueEpochDay = null))
        assertEquals(paid.completedDueEpochDays, edited.completedDueEpochDays)
    }

    @Test fun `old loan tracks remaining debt without inventing cash`() {
        val loan = oldEmi()
        val payments = historicalLoanPayments(loan, 18, today)
        val state = FinanceState(loans = listOf(loan), loanPayments = payments)

        assertEquals(18, payments.size)
        assertTrue(payments.none { it.affectsCashBalance })
        assertEquals(0L, PersonalBook(state).balance("Bank", today))
        assertEquals(93_017, loanBalanceWithAccruedInterest(loan, state, today))
        assertEquals(LocalDate.of(2026, 9, 1), nextLoanDue(loan, state))
        assertEquals(18_879, expectedLoanPayment(loan, state, LocalDate.of(2026, 9, 1)))
    }

    @Test fun `reopening paid schedule returns exact occurrence`() {
        val first = LocalDate.of(2026, 1, 5)
        val schedule = ScheduledPayment(
            id = "schedule", title = "Rent", amountMinor = 50_000, category = "Housing", account = bankId,
            startEpochDay = first.toEpochDay(), intervalUnit = ScheduleIntervalUnit.MONTHS
        )
        val paidFirst = completeScheduledOccurrence(schedule, first.toEpochDay())
        val paidSecond = completeScheduledOccurrence(paidFirst, first.plusMonths(1).toEpochDay())
        assertEquals(first.plusMonths(2), nextScheduledDue(paidSecond))

        val reopened = reopenScheduledOccurrence(paidSecond, first.toEpochDay())
        assertEquals(first, nextScheduledDue(reopened))
    }

    private val january = LocalDate.of(2026, 1, 1)
    private fun tenPercent(plan: LoanPlanType, monthly: Long = 0, repayments: List<PlannedLoanPayment> = emptyList()) = Loan(
        "ten", "Bank", LoanDirection.BORROWED, 100_000, "bank", january.toEpochDay(),
        planType = plan, annualInterestBps = 1_000, monthlyPaymentMinor = monthly, customRepayments = repayments
    )
    /** 73 days are a fifth of a year, so the interest is 20.00. */
    private fun proposed(loan: Loan) = proposedLoanPayment(loan, FinanceState(loans = listOf(loan)), january.plusDays(73))

    @Test fun `a proposed instalment pays the interest of the exact days and then the principal`() {
        assertEquals(ProposedLoanPayment(principalMinor = 8_000, interestMinor = 2_000), proposed(tenPercent(LoanPlanType.MONTHLY, monthly = 10_000)))
        assertEquals(10_000L, proposed(tenPercent(LoanPlanType.MONTHLY, monthly = 10_000)).amountMinor)
    }

    @Test fun `a loan without a due date left proposes everything that is owed`() {
        assertEquals(ProposedLoanPayment(100_000, 2_000), proposed(tenPercent(LoanPlanType.CUSTOM)))
    }

    @Test fun `a proposed payment never pays more principal than is owed`() {
        val tooMuch = PlannedLoanPayment("p", january.plusDays(73).toEpochDay(), 500_000)
        assertEquals(ProposedLoanPayment(100_000, 2_000), proposed(tenPercent(LoanPlanType.CUSTOM, repayments = listOf(tooMuch))))
    }

    @Test fun `an instalment smaller than the interest pays only interest`() {
        assertEquals(ProposedLoanPayment(0, 1_500), proposed(tenPercent(LoanPlanType.MONTHLY, monthly = 1_500)))
    }
}
