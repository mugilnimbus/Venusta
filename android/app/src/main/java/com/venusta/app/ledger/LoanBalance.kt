package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPlanType
import java.time.LocalDate
import java.util.TreeMap

/** The principal still owed at the end of [asOf], in the loan's currency; without a day, after everything recorded. */
fun loanOutstandingPrincipal(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.MAX): Long =
    loanPostings(loan, state).principal(asOf.toEpochDay()).coerceAtLeast(0L)

/**
 * Interest up to [asOf], less the interest already paid or added to the loan. It is calculated for display and posted when
 * it is paid (docs/MONEY_MODEL.md section 13).
 */
fun loanAccruedInterest(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.now()): Long =
    loanPostings(loan, state).unpaidInterest(asOf.toEpochDay())

fun loanBalanceWithAccruedInterest(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.now()): Long =
    loanOutstandingPrincipal(loan, state, asOf) + loanAccruedInterest(loan, state, asOf)

/** What is owed on a loan, never below zero, and by whom: [BORROWED][LoanDirection.BORROWED] when the user owes it. */
data class LoanStanding(val owedMinor: Long, val direction: LoanDirection)

/** What is owed with the interest so far. A running account turns around when a friend pays back more than was owed. */
fun loanStanding(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.now()): LoanStanding {
    if (loan.planType != LoanPlanType.OPEN) return LoanStanding(loanBalanceWithAccruedInterest(loan, state, asOf), loan.direction)
    val owed = loanPostings(loan, state).principal(asOf.toEpochDay())
    return if (owed >= 0) LoanStanding(owed, loan.direction) else LoanStanding(-owed, loan.direction.opposite)
}

private val LoanDirection.opposite get() = if (this == LoanDirection.BORROWED) LoanDirection.LENT else LoanDirection.BORROWED

internal fun loanPostings(loan: Loan, state: FinanceState) = LoanPostings(loan, PersonalBook(state).loan(loan))

/** What the postings of one loan add up to, with what is owed as a positive amount. */
internal class LoanPostings(private val loan: Loan, entries: List<JournalEntry>) {
    private class DayTotal(val principal: Long, val interestPaid: Long)

    private val terms = LoanTerms(loan)
    private val days = TreeMap<Long, DayTotal>()

    init { entries.forEach(::add) }

    fun add(entry: JournalEntry) {
        val sign = if (loan.direction == LoanDirection.BORROWED) -1L else 1L
        fun sum(key: AccountKey) = entry.postings.filter { it.account.key == key }.sumExact { it.amountMinor }
        change(entry.epochDay, sign * sum(AccountKey.LoanWith(loan.id)), -sign * sum(AccountKey.LoanInterest(loan.id)))
    }

    /** A payment that the plan expects. */
    fun pay(day: Long, payment: ProposedLoanPayment) = change(day, -payment.principalMinor, payment.interestMinor)

    /** Interest that nobody paid becomes part of the loan. */
    fun addInterest(day: Long, amountMinor: Long) = change(day, amountMinor, amountMinor)

    private fun change(day: Long, principal: Long, interestPaid: Long) {
        val before = days[day]
        days[day] = DayTotal(Math.addExact(before?.principal ?: 0L, principal), Math.addExact(before?.interestPaid ?: 0L, interestPaid))
    }

    fun principal(day: Long = Long.MAX_VALUE): Long = days.headMap(day, true).values.sumExact { it.principal }

    /** A lender's balance includes the interest up to its day, so counting starts again there. */
    fun unpaidInterest(asOf: Long): Long {
        if (!terms.hasInterest || asOf <= loan.startEpochDay) return 0L
        val told = loan.reconciledEpochDay?.takeIf { loan.reconciledBalanceMinor != null && it <= asOf }
        var day = maxOf(told ?: loan.startEpochDay, loan.startEpochDay)
        var owed = principal(day)
        var unpaid = 0L
        val stops = days.subMap(day, false, asOf, true).keys + terms.rateChangeDays.filter { it > day && it < asOf } + asOf
        stops.toSortedSet().forEach { stop ->
            unpaid += terms.interest(owed, day, stop)
            days[stop]?.takeIf { stop > day }?.let {
                unpaid = (unpaid - it.interestPaid).coerceAtLeast(0L)
                owed += it.principal
            }
            day = stop
        }
        return unpaid
    }
}
