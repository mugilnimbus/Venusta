package com.venusta.app.ledger

import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPlanType
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToLong

/** The due dates of a loan, in order. A running account has none. */
fun loanScheduleDates(loan: Loan): List<LocalDate> = when {
    loan.planType == LoanPlanType.OPEN -> emptyList()
    loan.planType == LoanPlanType.ONE_TIME -> listOf(
        loan.firstDueEpochDay?.let(LocalDate::ofEpochDay)
            ?: LocalDate.ofEpochDay(loan.startEpochDay).plusMonths(loan.termMonths.toLong())
    )
    loan.planType == LoanPlanType.CUSTOM -> loan.customRepayments.map { LocalDate.ofEpochDay(it.dueEpochDay) }.sorted()
    else -> firstMonthlyDue(loan).let { first -> (0 until loan.termMonths).map { first.plusMonths(it.toLong()) } }
}

private fun firstMonthlyDue(loan: Loan): LocalDate = loan.firstDueEpochDay?.let(LocalDate::ofEpochDay) ?: run {
    val month = YearMonth.from(LocalDate.ofEpochDay(loan.startEpochDay)).plusMonths(1)
    month.atDay(loan.dueDay.coerceIn(1, month.lengthOfMonth()))
}

/** How the interest of one loan is counted: on what, for how many days, and at which rate. */
internal class LoanTerms(private val loan: Loan) {
    val dueDays: List<Long> = loanScheduleDates(loan).map { it.toEpochDay() }
    private val changes = loan.rateChanges.sortedBy { it.epochDay }
    val rateChangeDays: List<Long> = changes.map { it.epochDay }
    val hasInterest: Boolean = loan.annualInterestBps > 0 || changes.any { it.annualInterestBps > 0 }

    fun rateOn(day: Long): Int = changes.lastOrNull { it.epochDay <= day }?.annualInterestBps ?: loan.annualInterestBps

    /** The interest from one day to another while [principalMinor] is owed and the rate does not change. */
    fun interest(principalMinor: Long, from: Long, to: Long): Long = when {
        principalMinor <= 0L -> 0L
        loan.interestBasis == LoanInterestBasis.FLAT -> flatInterestUntil(to) - flatInterestUntil(from)
        else -> interest(principalMinor, rateOn(from), days(from, to))
    }

    /** The interest of the longest month, which a monthly payment has to cover. */
    fun monthInterest(principalMinor: Long, annualInterestBps: Int): Long = when {
        loan.interestBasis == LoanInterestBasis.FLAT -> (flatInterest.toDouble() / dueDays.size.coerceAtLeast(1)).roundToLong()
        else -> interest(principalMinor, annualInterestBps, if (loan.dayCount == LoanDayCount.EQUAL_MONTHS) 30L else 31L)
    }

    /** All interest of a flat-rate loan: the first amount for the whole term. */
    val flatInterest: Long by lazy {
        if (loan.interestBasis != LoanInterestBasis.FLAT || dueDays.isEmpty()) 0L
        else if (loan.planType.monthly) (loan.principalMinor * (loan.annualInterestBps / 10_000.0) * loan.termMonths / 12.0).roundToLong()
        else interest(loan.principalMinor, loan.annualInterestBps, days(loan.startEpochDay, dueDays.last()))
    }

    /** Flat interest is the same for every instalment, and grows by the day between two due dates. */
    private fun flatInterestUntil(day: Long): Long {
        if (day <= loan.startEpochDay) return 0L
        val passed = dueDays.count { it <= day }
        if (passed == dueDays.size) return flatInterest
        val since = if (passed == 0) loan.startEpochDay else dueDays[passed - 1]
        val part = (day - since).toDouble() / (dueDays[passed] - since)
        return (flatInterest * (passed + part) / dueDays.size).roundToLong()
    }

    private fun interest(principalMinor: Long, annualInterestBps: Int, days: Long): Long =
        (principalMinor * (annualInterestBps / 10_000.0) * days / daysInYear).roundToLong().coerceAtLeast(0L)

    private val daysInYear = if (loan.dayCount == LoanDayCount.ACTUAL_365) 365.0 else 360.0

    private fun days(from: Long, to: Long): Long = if (loan.dayCount == LoanDayCount.EQUAL_MONTHS) monthDays(to) - monthDays(from) else to - from

    private val dueDay: Int by lazy { dueDays.firstOrNull()?.let { LocalDate.ofEpochDay(it).dayOfMonth } ?: loan.dueDay }

    /** Counts every month as 30 days. A due date that a short month brings forward keeps its place, so each period is one month. */
    private fun monthDays(epochDay: Long): Long {
        val date = LocalDate.ofEpochDay(epochDay)
        val day = if (date.dayOfMonth == date.lengthOfMonth()) maxOf(dueDay, date.dayOfMonth) else date.dayOfMonth
        return (date.year * 12L + date.monthValue) * 30L + minOf(day, 30)
    }
}
