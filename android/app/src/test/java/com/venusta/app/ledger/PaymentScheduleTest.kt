package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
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

    @Test fun `cycle cash requirement separates paid cash from remaining commitments`() {
        val today = LocalDate.of(2026, 8, 10)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 40_000, account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 7, 1).toEpochDay(),
            planType = LoanPlanType.MONTHLY, termMonths = 1, monthlyPaymentMinor = 10_000,
            firstDueEpochDay = LocalDate.of(2026, 8, 15).toEpochDay()
        )
        val schedule = ScheduledPayment(
            id = "subscription", title = "Software", amountMinor = 2_300,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 8, 12).toEpochDay()
        )
        val group = FriendGroup(
            id = "group", name = "Home", members = listOf("You", "Friend"),
            expenses = listOf(
                SharedExpense(
                    id = "shared", title = "Dinner", amountMinor = 4_000,
                    paidBy = "Friend", participants = listOf("You", "Friend"),
                    epochDay = today.toEpochDay()
                )
            )
        )
        val state = FinanceState(
            transactions = listOf(
                Transaction("expense", 5_000, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay())
            ),
            transfers = listOf(
                AccountTransfer("move", 2_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_CASH_ACCOUNT_ID, today.toEpochDay())
            ),
            loans = listOf(loan), scheduledPayments = listOf(schedule), groups = listOf(group)
        )

        val requirement = cycleCashRequirement(state, today)

        assertEquals(5_000L, requirement.paidSoFarMinor)
        assertEquals(10_000L, requirement.loanPaymentsDueMinor)
        assertEquals(2_300L, requirement.scheduledPaymentsDueMinor)
        assertEquals(2_000L, requirement.groupAmountsOwedMinor)
        assertEquals(14_300L, requirement.stillDueMinor)
        assertEquals(19_300L, requirement.expectedOutgoMinor)
        assertEquals(20_700L, requirement.availableAfterCommitmentsMinor)
        assertEquals(3, requirement.dueOccurrenceCount)
    }

    @Test fun `paid schedule moves from still due to paid without double counting`() {
        val due = LocalDate.of(2026, 8, 12)
        val schedule = ScheduledPayment(
            id = "subscription", title = "Software", amountMinor = 2_300,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = due.toEpochDay(), completedDueEpochDays = listOf(due.toEpochDay()),
            lastCompletedDueEpochDay = due.toEpochDay()
        )
        val paid = Transaction(
            id = "paid", amountMinor = 2_300, type = TransactionType.EXPENSE,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID, epochDay = due.toEpochDay(),
            scheduledPaymentId = schedule.id, scheduledDueEpochDay = due.toEpochDay()
        )
        val completed = cycleCashRequirement(FinanceState(transactions = listOf(paid), scheduledPayments = listOf(schedule)), due)
        assertEquals(2_300L, completed.paidSoFarMinor)
        assertEquals(0L, completed.stillDueMinor)
        assertEquals(2_300L, completed.expectedOutgoMinor)

        val reopened = cycleCashRequirement(
            FinanceState(scheduledPayments = listOf(reopenScheduledOccurrence(schedule, due.toEpochDay()))),
            due
        )
        assertEquals(0L, reopened.paidSoFarMinor)
        assertEquals(2_300L, reopened.stillDueMinor)
        assertEquals(2_300L, reopened.expectedOutgoMinor)
    }

    @Test fun `full loan instalment is cash required while only interest is spent`() {
        val due = LocalDate.of(2026, 8, 10)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 50_000, account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 7, 1).toEpochDay(),
            planType = LoanPlanType.MONTHLY, termMonths = 1, monthlyPaymentMinor = 11_000,
            firstDueEpochDay = due.toEpochDay(), initialCashImpactMinor = 0,
            initialAccountChangeMinor = 0
        )
        val payment = LoanPayment(
            id = "payment", loanId = loan.id, amountMinor = 11_000,
            principalMinor = 10_000, interestMinor = 1_000, account = DEFAULT_BANK_ACCOUNT_ID,
            epochDay = due.toEpochDay(), scheduledDueEpochDay = due.toEpochDay()
        )
        val state = FinanceState(loans = listOf(loan), loanPayments = listOf(payment))
        val requirement = cycleCashRequirement(state, due)
        val cycle = monthlyCycle(due, state.monthStartDay)
        val spent = reportLines(state, ReportQuery(cycle.start, due)).sumOf { it.spendingImpactMinor }

        assertEquals(11_000L, requirement.paidSoFarMinor)
        assertEquals(11_000L, requirement.expectedOutgoMinor)
        assertEquals(1_000L, spent)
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
        assertEquals(0, overallBalance(state))
        assertEquals(93_017, loanBalanceWithAccruedInterest(loan, state, today))
        assertEquals(LocalDate.of(2026, 9, 1), nextLoanDue(loan, state))
        assertEquals(18_879, expectedLoanPayment(loan, state, LocalDate.of(2026, 9, 1)))
    }

    @Test fun `current remainder adds only cash still available`() {
        val loan = oldEmi(LoanCashTreatment.CURRENT_REMAINDER, cashMinor = 20_000)
        val state = FinanceState(loans = listOf(loan), loanPayments = historicalLoanPayments(loan, 18, today))

        assertEquals(20_000, overallBalance(state))
        assertEquals(20_000L, accountBalances(state)["Bank"])
        assertEquals(93_017, totalLoanLiabilities(state, today))
    }

    @Test fun `full history reconstructs disbursement and past cash payments`() {
        val loan = oldEmi(LoanCashTreatment.FULL_HISTORY, cashMinor = 400_000, reconciledMinor = null)
        val payments = historicalLoanPayments(loan, 18, today)
        val state = FinanceState(loans = listOf(loan), loanPayments = payments)

        assertTrue(payments.all { it.affectsCashBalance })
        assertEquals(400_000 - payments.sumOf { it.amountMinor }, overallBalance(state))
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
}
