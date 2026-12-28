package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import java.time.LocalDate
import java.time.YearMonth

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

fun upcomingPayments(state: FinanceState, today: LocalDate = LocalDate.now()): List<UpcomingPayment> = buildList {
    state.loans.forEach { loan ->
        nextLoanDue(loan, state)?.let { due ->
            add(UpcomingPayment(
                key = "loan:${loan.id}:${due.toEpochDay()}",
                title = if (loan.direction == LoanDirection.BORROWED) "Payment to ${loan.counterparty}" else "Payment from ${loan.counterparty}",
                amountMinor = expectedLoanPayment(loan, state, due), account = loanPaymentAccount(loan, state.financialAccounts), dueDate = due,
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

/** What the user has to pay tomorrow in one currency. */
fun tomorrowOutgoing(payments: List<UpcomingPayment>, currency: String, today: LocalDate): Long =
    payments.filter { !it.incoming && it.currencyCode == currency && it.dueDate == today.plusDays(1) }.sumExact { it.amountMinor }
