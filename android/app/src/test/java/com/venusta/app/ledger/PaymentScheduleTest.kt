package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class PaymentScheduleTest {
    private val jan1 = LocalDate.of(2026, 1, 1)
    private val paid = ScheduledPayment(
        "s", "Rent", 100_00, "Housing", "bank", jan1.toEpochDay(), 1, ScheduleIntervalUnit.MONTHS,
        completedDueEpochDays = listOf(jan1, jan1.plusMonths(1), jan1.plusMonths(2)).map { it.toEpochDay() },
        lastCompletedDueEpochDay = jan1.plusMonths(2).toEpochDay()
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

    @Test fun `month end schedule keeps original day anchor`() {
        val start = LocalDate.of(2026, 1, 31)
        val afterFebruary = ScheduledPayment(
            id = "sub", title = "Rent", amountMinor = 100, category = "Bills", account = "Bank",
            startEpochDay = start.toEpochDay(), intervalUnit = ScheduleIntervalUnit.MONTHS,
            lastCompletedDueEpochDay = LocalDate.of(2026, 2, 28).toEpochDay()
        )
        assertEquals(LocalDate.of(2026, 3, 31), nextScheduledDue(afterFebruary))
    }

    @Test fun `a payment every two weeks is due 14 days later`() {
        val start = LocalDate.of(2026, 1, 31)
        val gym = ScheduledPayment("gym", "Gym", 2_000, "Health", "Bank", start.toEpochDay(), intervalUnit = ScheduleIntervalUnit.WEEKS, intervalCount = 2)
        assertEquals(LocalDate.of(2026, 2, 14), nextScheduledDue(completeScheduledOccurrence(gym, start.toEpochDay())))
    }

    @Test fun `moving the start date keeps paid months paid`() {
        val edited = rebaseScheduledCompletions(paid, paid.copy(startEpochDay = LocalDate.of(2026, 1, 5).toEpochDay(), completedDueEpochDays = emptyList(), lastCompletedDueEpochDay = null))
        assertEquals(LocalDate.of(2026, 4, 5), nextScheduledDue(edited))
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

    @Test fun `an instalment smaller than the interest pays only interest`() {
        assertEquals(ProposedLoanPayment(0, 1_500), proposed(tenPercent(LoanPlanType.MONTHLY, monthly = 1_500)))
    }
}
