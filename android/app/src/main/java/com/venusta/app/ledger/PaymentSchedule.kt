package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

data class MonthlyCycle(val start: LocalDate, val endInclusive: LocalDate)

enum class UpcomingPaymentKind { LOAN, SCHEDULED }

data class UpcomingPayment(
    val key: String,
    val title: String,
    val amountMinor: Long,
    val account: String,
    val dueDate: LocalDate,
    val reminderDaysBefore: Int,
    val kind: UpcomingPaymentKind,
    val referenceId: String,
    val incoming: Boolean = false,
    /** The currency of the account that pays or receives it. */
    val currencyCode: String
)

/**
 * The money the user needs for one monthly cycle. Paid has already left the user's accounts. Still due is every unpaid
 * loan instalment and schedule up to the end of the cycle, late ones included, and what the user owes to groups.
 * Expected incoming money does not lower it.
 */
data class CycleCashRequirement(
    val cycle: MonthlyCycle,
    val paidSoFarMinor: Long,
    val loanPaymentsDueMinor: Long,
    val scheduledPaymentsDueMinor: Long,
    val groupAmountsOwedMinor: Long,
    val stillDueMinor: Long,
    val expectedOutgoMinor: Long,
    val availableAfterCommitmentsMinor: Long,
    val dueOccurrenceCount: Int
)

fun monthlyCycle(today: LocalDate, requestedStartDay: Int): MonthlyCycle {
    val day = requestedStartDay.coerceIn(1, 31)
    fun startOf(month: YearMonth) = month.atDay(day.coerceAtMost(month.lengthOfMonth()))
    val thisMonth = YearMonth.from(today)
    val candidate = startOf(thisMonth)
    val start = if (today.isBefore(candidate)) startOf(thisMonth.minusMonths(1)) else candidate
    val end = startOf(YearMonth.from(start).plusMonths(1)).minusDays(1)
    return MonthlyCycle(start, end)
}

fun loanScheduleDates(loan: Loan): List<LocalDate> = when (loan.planType) {
    LoanPlanType.ONE_TIME -> listOf(
        loan.firstDueEpochDay?.let(LocalDate::ofEpochDay)
            ?: LocalDate.ofEpochDay(loan.startEpochDay).plusMonths(loan.termMonths.toLong())
    )
    LoanPlanType.CUSTOM -> loan.customRepayments.map { LocalDate.ofEpochDay(it.dueEpochDay) }.sorted()
    LoanPlanType.MONTHLY, LoanPlanType.EMI -> {
        val start = loan.firstDueEpochDay?.let(LocalDate::ofEpochDay) ?: run {
            val month = YearMonth.from(LocalDate.ofEpochDay(loan.startEpochDay)).plusMonths(1)
            month.atDay(loan.dueDay.coerceIn(1, month.lengthOfMonth()))
        }
        (0 until loan.termMonths).map { start.plusMonths(it.toLong()) }
    }
}

fun nextScheduledDue(payment: ScheduledPayment): LocalDate? {
    if (!payment.active) return null
    val start = LocalDate.ofEpochDay(payment.startEpochDay)
    if (payment.completedDueEpochDays.isEmpty() && payment.lastCompletedDueEpochDay != null) {
        for (occurrence in 0 until 20_000) {
            val due = occurrenceFrom(start, occurrence, payment.intervalCount, payment.intervalUnit)
            if (due.toEpochDay() > payment.lastCompletedDueEpochDay) return due
        }
        return null
    }
    val completed = (payment.completedDueEpochDays + listOfNotNull(payment.lastCompletedDueEpochDay)).toSet()
    for (occurrence in 0 until 20_000) {
        val due = occurrenceFrom(start, occurrence, payment.intervalCount, payment.intervalUnit)
        if (due.toEpochDay() !in completed) return due
    }
    return null
}

/**
 * Keeps paid occurrences paid when an edit moves the start date or changes the interval.
 * Each date already paid marks the new occurrence nearest to it, if that occurrence is less than half an
 * interval away. An edit that keeps the timing keeps the completed dates unchanged.
 */
fun rebaseScheduledCompletions(previous: ScheduledPayment, edited: ScheduledPayment): ScheduledPayment {
    val timingChanged = previous.startEpochDay != edited.startEpochDay ||
        previous.intervalCount != edited.intervalCount || previous.intervalUnit != edited.intervalUnit
    val paidDates = (previous.completedDueEpochDays + listOfNotNull(previous.lastCompletedDueEpochDay)).distinct()
    if (!timingChanged) return edited.copy(
        completedDueEpochDays = previous.completedDueEpochDays,
        lastCompletedDueEpochDay = previous.lastCompletedDueEpochDay
    )
    val paidThrough = paidDates.maxOrNull() ?: return edited.copy(completedDueEpochDays = emptyList(), lastCompletedDueEpochDay = null)
    val start = LocalDate.ofEpochDay(edited.startEpochDay)
    val paid = buildList {
        for (occurrence in 0 until 20_000) {
            val due = occurrenceFrom(start, occurrence, edited.intervalCount, edited.intervalUnit).toEpochDay()
            val next = occurrenceFrom(start, occurrence + 1, edited.intervalCount, edited.intervalUnit).toEpochDay()
            val halfInterval = (next - due) / 2.0
            if (due - halfInterval > paidThrough) break
            if (paidDates.any { kotlin.math.abs(it - due) < halfInterval }) add(due)
        }
    }
    return edited.copy(completedDueEpochDays = paid, lastCompletedDueEpochDay = paid.maxOrNull())
}

fun completeScheduledOccurrence(payment: ScheduledPayment, dueEpochDay: Long): ScheduledPayment {
    val completed = (payment.completedDueEpochDays + listOfNotNull(payment.lastCompletedDueEpochDay) + dueEpochDay).distinct().sorted()
    return payment.copy(completedDueEpochDays = completed, lastCompletedDueEpochDay = completed.maxOrNull())
}

fun reopenScheduledOccurrence(payment: ScheduledPayment, dueEpochDay: Long): ScheduledPayment {
    val completed = (payment.completedDueEpochDays + listOfNotNull(payment.lastCompletedDueEpochDay))
        .filterNot { it == dueEpochDay }.distinct().sorted()
    return payment.copy(completedDueEpochDays = completed, lastCompletedDueEpochDay = completed.maxOrNull())
}

private fun occurrenceFrom(start: LocalDate, occurrence: Int, count: Int, unit: ScheduleIntervalUnit): LocalDate = when (unit) {
    ScheduleIntervalUnit.DAYS -> start.plusDays(count.toLong() * occurrence)
    ScheduleIntervalUnit.WEEKS -> start.plusWeeks(count.toLong() * occurrence)
    ScheduleIntervalUnit.MONTHS -> start.plusMonths(count.toLong() * occurrence)
    ScheduleIntervalUnit.YEARS -> start.plusYears(count.toLong() * occurrence)
}

internal fun scheduledOccurrencesThrough(payment: ScheduledPayment, endInclusive: LocalDate): List<LocalDate> {
    if (!payment.active) return emptyList()
    val start = LocalDate.ofEpochDay(payment.startEpochDay)
    val completed = (payment.completedDueEpochDays + listOfNotNull(payment.lastCompletedDueEpochDay)).toSet()
    val legacyCompletedThrough = payment.lastCompletedDueEpochDay.takeIf { payment.completedDueEpochDays.isEmpty() }
    return buildList {
        for (occurrence in 0 until 20_000) {
            val due = occurrenceFrom(start, occurrence, payment.intervalCount, payment.intervalUnit)
            if (due.isAfter(endInclusive)) break
            if ((legacyCompletedThrough == null || due.toEpochDay() > legacyCompletedThrough) && due.toEpochDay() !in completed) add(due)
        }
    }
}

private fun unpaidLoanScheduleDates(loan: Loan, state: FinanceState): List<LocalDate> {
    if (loanOutstandingPrincipal(loan, state) <= 0) return emptyList()
    val payments = state.loanPayments.filter { it.loanId == loan.id }
    val explicitlyCompleted = payments.mapNotNull { it.scheduledDueEpochDay }.toSet()
    var unmatchedLegacy = payments.count { it.scheduledDueEpochDay == null }
    return loanScheduleDates(loan).filter { due ->
        when {
            due.toEpochDay() in explicitlyCompleted -> false
            unmatchedLegacy > 0 -> { unmatchedLegacy--; false }
            else -> true
        }
    }
}

fun nextLoanDue(loan: Loan, state: FinanceState): LocalDate? {
    return unpaidLoanScheduleDates(loan, state).firstOrNull()
}

fun expectedLoanPayment(loan: Loan, state: FinanceState, due: LocalDate): Long {
    val principal = loanOutstandingPrincipal(loan, state)
    val interest = loanAccruedInterest(loan, state, due)
    return when (loan.planType) {
        LoanPlanType.ONE_TIME -> principal + interest
        LoanPlanType.CUSTOM -> loan.customRepayments.firstOrNull { it.dueEpochDay == due.toEpochDay() }?.amountMinor ?: principal + interest
        LoanPlanType.MONTHLY -> loan.monthlyPaymentMinor.coerceAtLeast(1L).coerceAtMost(principal + interest)
        LoanPlanType.EMI -> loan.monthlyPaymentMinor.takeIf { it > 0 }
            ?.coerceAtMost(principal + interest)
            ?: calculateEmiPaymentMinor(loan.principalMinor, loan.annualInterestBps, loan.termMonths).coerceAtMost(principal + interest)
    }
}

/** A payment of a loan, split into what pays the loan down and what is interest. */
data class ProposedLoanPayment(val principalMinor: Long, val interestMinor: Long) {
    val amountMinor: Long get() = principalMinor + interestMinor
}

/** The payment to make when the interest runs up to [on]: the due date, or today when the loan has no due date left. */
fun proposedLoanPayment(loan: Loan, state: FinanceState, on: LocalDate): ProposedLoanPayment {
    val expected = expectedLoanPayment(loan, state, on)
    val interest = loanAccruedInterest(loan, state, on).coerceAtMost(expected)
    return ProposedLoanPayment((expected - interest).coerceIn(0L, loanOutstandingPrincipal(loan, state)), interest)
}

fun upcomingPayments(state: FinanceState, today: LocalDate = LocalDate.now()): List<UpcomingPayment> = buildList {
    state.loans.forEach { loan ->
        nextLoanDue(loan, state)?.let { due ->
            add(UpcomingPayment(
                key = "loan:${loan.id}:${due.toEpochDay()}",
                title = if (loan.direction == LoanDirection.BORROWED) "Payment to ${loan.counterparty}" else "Payment from ${loan.counterparty}",
                amountMinor = expectedLoanPayment(loan, state, due), account = loan.account, dueDate = due,
                reminderDaysBefore = loan.reminderDaysBefore, kind = UpcomingPaymentKind.LOAN,
                referenceId = loan.id, incoming = loan.direction == LoanDirection.LENT,
                currencyCode = referenceCurrency(state, loan.account)
            ))
        }
    }
    state.scheduledPayments.forEach { payment ->
        nextScheduledDue(payment)?.let { due ->
            add(UpcomingPayment(
                key = "scheduled:${payment.id}:${due.toEpochDay()}", title = payment.title,
                amountMinor = payment.amountMinor, account = payment.account, dueDate = due,
                reminderDaysBefore = payment.reminderDaysBefore, kind = UpcomingPaymentKind.SCHEDULED,
                referenceId = payment.id, currencyCode = referenceCurrency(state, payment.account)
            ))
        }
    }
}.sortedWith(compareBy<UpcomingPayment> { it.dueDate }.thenBy { it.title.lowercase() })

/** The instalments of a loan that are due by [end] and not paid yet, late ones included, each as the payment that would settle it. */
fun plannedLoanPayments(loan: Loan, state: FinanceState, end: LocalDate): List<LoanPayment> {
    val planned = mutableListOf<LoanPayment>()
    unpaidLoanScheduleDates(loan, state).filter { !it.isAfter(end) }.forEach { due ->
        val payment = proposedLoanPayment(loan, state.copy(loanPayments = state.loanPayments + planned), due)
        if (payment.amountMinor > 0L) planned += LoanPayment(
            id = "plan:${loan.id}:${due.toEpochDay()}", loanId = loan.id,
            amountMinor = payment.amountMinor, principalMinor = payment.principalMinor, interestMinor = payment.interestMinor,
            account = loan.account, epochDay = due.toEpochDay(), scheduledDueEpochDay = due.toEpochDay(), affectsCashBalance = false
        )
    }
    return planned
}

/** Creates only instalments the user explicitly confirms were already paid. */
fun historicalLoanPayments(loan: Loan, paidInstallments: Int, today: LocalDate = LocalDate.now()): List<LoanPayment> {
    if (paidInstallments <= 0) return emptyList()
    val generated = mutableListOf<LoanPayment>()
    val calculationLoan = loan.copy(reconciledBalanceMinor = null, reconciledEpochDay = null)
    var scratch = FinanceState(loans = listOf(calculationLoan))
    loanScheduleDates(calculationLoan).filter { !it.isAfter(today) }.take(paidInstallments).forEachIndexed { index, due ->
        val outstanding = loanOutstandingPrincipal(calculationLoan, scratch)
        if (outstanding <= 0) return@forEachIndexed
        val interest = loanAccruedInterest(calculationLoan, scratch, due)
        val total = expectedLoanPayment(calculationLoan, scratch, due).coerceAtLeast(interest + 1L)
        val principal = (total - interest).coerceIn(0L, outstanding)
        val actualTotal = principal + interest
        val payment = LoanPayment(
            id = UUID.nameUUIDFromBytes("loan:${loan.id}:paid:${due.toEpochDay()}".toByteArray()).toString(),
            loanId = loan.id, amountMinor = actualTotal, principalMinor = principal, interestMinor = interest,
            account = loan.account, epochDay = due.toEpochDay(),
            note = "Historical instalment ${index + 1} confirmed paid during loan setup",
            scheduledDueEpochDay = due.toEpochDay(),
            affectsCashBalance = loan.cashTreatment == LoanCashTreatment.FULL_HISTORY,
            origin = LoanPaymentOrigin.HISTORICAL_RECONCILIATION
        )
        generated += payment
        scratch = scratch.copy(loanPayments = generated.toList())
    }
    return generated
}

/** What the user has to pay tomorrow in one currency. */
fun tomorrowOutgoing(payments: List<UpcomingPayment>, currency: String, today: LocalDate): Long =
    payments.filter { !it.incoming && it.currencyCode == currency && it.dueDate == today.plusDays(1) }.sumExact { it.amountMinor }
