package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.AccountNature
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.UnpaidInterest
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToLong

/** The longest plan, in months. */
const val MAX_LOAN_MONTHS = 1_200

/** A payment of a loan, split into what pays the loan down and what is interest. */
data class ProposedLoanPayment(val principalMinor: Long, val interestMinor: Long) {
    val amountMinor: Long get() = principalMinor + interestMinor
}

/** One payment of the plan, and what is owed after it. */
data class LoanPlanRow(val date: LocalDate, val payment: ProposedLoanPayment, val leftMinor: Long, val paid: Boolean)

/** Every payment as agreed, before any is made. */
fun agreedLoanPlan(loan: Loan): List<LoanPlanRow> = untouched(loan).let { postings ->
    planRows(loan, postings, loanScheduleDates(loan).map { it.toEpochDay() })
}

/** The recorded payments of a loan, and then every payment that is still due. */
fun loanPlan(loan: Loan, state: FinanceState): List<LoanPlanRow> {
    val postings = loanPostings(loan, state)
    val paid = state.loanPayments.filter { it.loanId == loan.id }.sortedBy { it.epochDay }.map {
        LoanPlanRow(LocalDate.ofEpochDay(it.epochDay), ProposedLoanPayment(it.principalMinor, it.interestMinor), postings.principal(it.epochDay).coerceAtLeast(0L), paid = true)
    }
    return paid + planRows(loan, postings, unpaidDueDays(loan, state))
}

private fun planRows(loan: Loan, postings: LoanPostings, dueDays: List<Long>): List<LoanPlanRow> = expectedPayments(loan, postings, dueDays).map { (due, payment) ->
    LoanPlanRow(LocalDate.ofEpochDay(due), payment, postings.principal().coerceAtLeast(0L), paid = false)
}.toList()

fun nextLoanDue(loan: Loan, state: FinanceState): LocalDate? =
    if (loanOutstandingPrincipal(loan, state) <= 0) null else unpaidDueDays(loan, state).firstOrNull()?.let(LocalDate::ofEpochDay)

fun expectedLoanPayment(loan: Loan, state: FinanceState, due: LocalDate): Long =
    LoanInstalments(loan).expected(loanPostings(loan, state), due.toEpochDay())

/** The payment to make when the interest runs up to [on]: the due date, or today when the loan has no due date left. */
fun proposedLoanPayment(loan: Loan, state: FinanceState, on: LocalDate): ProposedLoanPayment =
    LoanInstalments(loan).proposed(loanPostings(loan, state), on.toEpochDay())

/** Splits an amount that was paid: the interest up to [on] first, and then the principal. More than what is owed counts as interest. */
fun splitLoanPayment(loan: Loan, state: FinanceState, amountMinor: Long, on: LocalDate): ProposedLoanPayment {
    if (loan.planType == LoanPlanType.OPEN) return ProposedLoanPayment(amountMinor, 0L)
    val postings = loanPostings(loan, state)
    val interest = postings.unpaidInterest(on.toEpochDay()).coerceAtMost(amountMinor)
    val principal = (amountMinor - interest).coerceAtMost(postings.principal().coerceAtLeast(0L))
    return ProposedLoanPayment(principal, amountMinor - principal)
}

/** The instalments of a loan that are due by [end] and not paid yet, late ones included, each as the payment that would settle it. */
fun plannedLoanPayments(loan: Loan, state: FinanceState, end: LocalDate): List<LoanPayment> =
    expectedPayments(loan, loanPostings(loan, state), unpaidDueDays(loan, state).filter { it <= end.toEpochDay() }).map { (due, payment) ->
        LoanPayment(
            id = "plan:${loan.id}:$due", loanId = loan.id,
            amountMinor = payment.amountMinor, principalMinor = payment.principalMinor, interestMinor = payment.interestMinor,
            account = loan.account, epochDay = due, scheduledDueEpochDay = due, affectsCashBalance = false
        )
    }.toList()

/** Creates only instalments the user explicitly confirms were already paid. */
fun historicalLoanPayments(loan: Loan, paidInstallments: Int, today: LocalDate = LocalDate.now()): List<LoanPayment> {
    val dues = loanScheduleDates(loan).map { it.toEpochDay() }.filter { it <= today.toEpochDay() }.take(paidInstallments.coerceAtLeast(0))
    return expectedPayments(loan, untouched(loan), dues).mapIndexed { index, (due, payment) ->
        LoanPayment(
            id = UUID.nameUUIDFromBytes("loan:${loan.id}:paid:$due".toByteArray()).toString(),
            loanId = loan.id, amountMinor = payment.amountMinor, principalMinor = payment.principalMinor, interestMinor = payment.interestMinor,
            account = loan.account, epochDay = due,
            note = "Historical instalment ${index + 1} confirmed paid during loan setup",
            scheduledDueEpochDay = due,
            affectsCashBalance = loan.cashTreatment == LoanCashTreatment.FULL_HISTORY,
            origin = LoanPaymentOrigin.HISTORICAL_RECONCILIATION
        )
    }.toList()
}

/** The payment that Venusta calculates for the first due date, whatever the user entered. */
fun calculatedLoanPayment(loan: Loan): Long = loan.copy(monthlyPaymentMinor = 0).let { calculated ->
    loanScheduleDates(calculated).firstOrNull()?.let { LoanInstalments(calculated).proposed(untouched(calculated), it.toEpochDay()).amountMinor } ?: 0L
}

/** How many payments of the entered amount repay the loan, or null when it is never repaid. */
fun monthsToRepay(loan: Loan): Int? {
    if (loan.monthlyPaymentMinor <= 0 || smallestLoanPayment(loan) != null) return null
    val longest = loan.copy(planType = LoanPlanType.MONTHLY, termMonths = MAX_LOAN_MONTHS)
    val postings = untouched(longest)
    val payments = expectedPayments(longest, postings, loanScheduleDates(longest).map { it.toEpochDay() }).count()
    return payments.takeIf { postings.principal() <= 0L }
}

/** The account that pays a loan or receives its payments: the loan's own, unless that is a debt itself. */
fun loanPaymentAccount(loan: Loan, accounts: List<FinancialAccount>): String =
    if (accounts.firstOrNull { it.id == loan.account }?.nature != AccountNature.LIABILITY) loan.account
    else accounts.firstOrNull { it.active && it.nature == AccountNature.ASSET }?.id ?: loan.account

/** The loan as agreed, before any payment. */
private fun untouched(loan: Loan): LoanPostings = loan.copy(reconciledBalanceMinor = null, reconciledEpochDay = null).let { agreed ->
    LoanPostings(agreed, PersonalBook(FinanceState(loans = listOf(agreed)), today = LocalDate.ofEpochDay(loan.startEpochDay)).loan(agreed))
}

/** A payment without a due date settles the oldest one. */
private fun unpaidDueDays(loan: Loan, state: FinanceState): List<Long> {
    val payments = state.loanPayments.filter { it.loanId == loan.id }
    val settled = payments.mapNotNull { it.scheduledDueEpochDay }.toSet()
    return loanScheduleDates(loan).map { it.toEpochDay() }.filter { it !in settled }.drop(payments.count { it.scheduledDueEpochDay == null })
}

/** Pays each due date on its day, in order, and gives each payment. [postings] holds what is owed after it. */
private fun expectedPayments(loan: Loan, postings: LoanPostings, dueDays: List<Long>): Sequence<Pair<Long, ProposedLoanPayment>> {
    val instalments = LoanInstalments(loan)
    return dueDays.asSequence().takeWhile { postings.principal() > 0L }.map { due ->
        val payment = instalments.proposed(postings, due)
        postings.pay(due, payment)
        if (loan.unpaidInterest == UnpaidInterest.ADDED) postings.unpaidInterest(due).takeIf { it > 0L }?.let { postings.addInterest(due, it) }
        due to payment
    }.filter { (_, payment) -> payment.amountMinor > 0L }
}

/** What the contract asks on each due date. */
private class LoanInstalments(private val loan: Loan) {
    private val terms = LoanTerms(loan)
    private val rateChanges = loan.rateChanges.sortedBy { it.epochDay }
    private val calculated: Map<Long, Long> by lazy(::calculate)

    fun proposed(postings: LoanPostings, on: Long): ProposedLoanPayment {
        val expected = expected(postings, on)
        val interest = postings.unpaidInterest(on).coerceAtMost(expected)
        return ProposedLoanPayment((expected - interest).coerceIn(0L, postings.principal().coerceAtLeast(0L)), interest)
    }

    fun expected(postings: LoanPostings, on: Long): Long {
        val interest = postings.unpaidInterest(on)
        val everything = postings.principal().coerceAtLeast(0L) + interest
        val last = on == terms.dueDays.lastOrNull()
        return when (loan.planType) {
            LoanPlanType.ONE_TIME, LoanPlanType.OPEN -> everything
            LoanPlanType.CUSTOM -> loan.customRepayments.firstOrNull { it.dueEpochDay == on }?.amountMinor ?: everything
            LoanPlanType.MONTHLY -> (entered(on) ?: 1L).coerceAtMost(everything)
            LoanPlanType.EMI -> (entered(on) ?: calculated[on].takeUnless { last } ?: everything).coerceAtMost(everything)
            LoanPlanType.BALLOON -> if (last) everything else (entered(on) ?: calculated[on] ?: everything).coerceAtMost(everything)
            LoanPlanType.EQUAL_PRINCIPAL -> if (last) everything else calculated[on]?.let { it + interest }?.coerceAtMost(everything) ?: everything
            LoanPlanType.INTEREST_ONLY -> if (last || on !in terms.dueDays) everything else interest
        }
    }

    /** The payment that the user entered for [due]. After a rate change without one, a fixed payment stays and an EMI is calculated again. */
    private fun entered(due: Long): Long? {
        val before = rateChanges.filter { it.epochDay < due }
        val latest = if (loan.planType == LoanPlanType.MONTHLY) before.lastOrNull { it.monthlyPaymentMinor != null } else before.lastOrNull()
        return (if (latest == null) loan.monthlyPaymentMinor else latest.monthlyPaymentMinor)?.takeIf { it > 0 }
    }

    /**
     * The payment, or for equal principal its principal, on every due date. It is calculated at the start and again when the
     * rate or the amount owed changes, for the due dates that are left. Late and extra payments do not change it.
     */
    private fun calculate(): Map<Long, Long> {
        val flat = loan.interestBasis == LoanInterestBasis.FLAT
        val fees = loan.fees.filter { it.account == null }.groupBy({ it.epochDay }, { it.amountMinor })
        val told = loan.reconciledEpochDay?.takeIf { loan.reconciledBalanceMinor != null }
        val turns = (terms.rateChangeDays + fees.keys + listOfNotNull(told)).toSortedSet()
        val result = linkedMapOf<Long, Long>()
        var owed = loan.principalMinor
        var day = loan.startEpochDay
        var payment: Long? = null
        terms.dueDays.forEachIndexed { index, due ->
            var interest = 0L
            turns.filter { it in day until due }.forEach { turn ->
                interest += terms.interest(owed, day, turn)
                day = turn
                owed += fees[turn].orEmpty().sumExact { it }
                if (turn == told) { owed = loan.reconciledBalanceMinor!!; interest = 0L }
                payment = null
            }
            val left = terms.dueDays.size - index
            val next = payment ?: when {
                loan.planType == LoanPlanType.EQUAL_PRINCIPAL -> (owed.toDouble() / left).roundToLong()
                flat -> ((owed + terms.interest(owed, day, terms.dueDays.last()) - loan.balloonMinor).toDouble() / left).roundToLong()
                else -> calculateEmiPaymentMinor(owed, terms.rateOn(day), left, loan.balloonMinor)
            }
            payment = next
            result[due] = next
            interest += terms.interest(owed, day, due)
            owed -= if (loan.planType == LoanPlanType.EQUAL_PRINCIPAL) next else (entered(due) ?: next) - interest
            day = due
        }
        return result
    }
}
