package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import java.time.LocalDate
import kotlin.math.roundToLong

/** The principal still owed at the end of [asOf], in the loan's currency; without a day, after everything recorded. */
fun loanOutstandingPrincipal(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.MAX): Long =
    LoanPostings(loan, PersonalBook(state)).principal(asOf).coerceAtLeast(0L)

/**
 * Interest up to [asOf], less the interest already paid. It is calculated for display and posted when it is paid
 * (docs/MONEY_MODEL.md section 13). A lender's balance includes the interest up to its day, so counting starts again there.
 */
fun loanAccruedInterest(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.now()): Long {
    if (loan.annualInterestBps <= 0 || asOf.toEpochDay() <= loan.startEpochDay) return 0L
    val postings = LoanPostings(loan, PersonalBook(state))
    val reconciledOn = loan.reconciledEpochDay?.takeIf { loan.reconciledBalanceMinor != null && it <= asOf.toEpochDay() }
    var day = maxOf(reconciledOn ?: loan.startEpochDay, loan.startEpochDay)
    var accrued = 0L
    fun accrueUntil(next: Long) {
        accrued += dailyInterest(postings.principal(LocalDate.ofEpochDay(day)).coerceAtLeast(0L), loan.annualInterestBps, next - day)
        day = next
    }
    postings.interestPaidByDay().filterKeys { it > day && it <= asOf.toEpochDay() }.toSortedMap().forEach { (paidOn, interest) ->
        accrueUntil(paidOn)
        accrued = (accrued - interest).coerceAtLeast(0L)
    }
    accrueUntil(asOf.toEpochDay())
    return accrued
}

fun loanBalanceWithAccruedInterest(loan: Loan, state: FinanceState, asOf: LocalDate = LocalDate.now()): Long =
    loanOutstandingPrincipal(loan, state, asOf) + loanAccruedInterest(loan, state, asOf)

private fun dailyInterest(principalMinor: Long, annualInterestBps: Int, days: Long): Long =
    (principalMinor * (annualInterestBps / 10_000.0) * days / 365.0).roundToLong().coerceAtLeast(0L)

/** The postings of one loan, with what is owed as a positive amount. */
private class LoanPostings(loan: Loan, book: PersonalBook) {
    private val entries = book.loan(loan)
    private val journal = Journal(entries)
    private val account = book.loanAccount(loan)
    private val sign = if (loan.direction == LoanDirection.BORROWED) -1L else 1L

    fun principal(day: LocalDate): Long = sign * journal.balance(account, day)

    /** Every day with a payment, also when the payment held no interest. */
    fun interestPaidByDay(): Map<Long, Long> = entries.filter { it.record.kind == RecordKind.LOAN_PAYMENT }.groupBy { it.epochDay }.mapValues { (_, paid) ->
        -sign * paid.flatMap { it.postings }.filter { it.account.key is AccountKey.LoanInterest }.sumExact { it.amountMinor }
    }
}
