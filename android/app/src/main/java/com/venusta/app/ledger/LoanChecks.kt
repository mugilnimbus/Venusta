package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.UnpaidInterest

/** What is wrong with the terms of a loan, in words for the user, or null when it can be saved. */
fun loanProblem(loan: Loan): String? {
    val flat = loan.interestBasis == LoanInterestBasis.FLAT
    val rates = 0..1_000_000
    return when {
        loan.counterparty.isBlank() -> "Enter who the loan is with."
        loan.principalMinor <= 0 -> "Enter an amount above zero."
        loan.annualInterestBps !in rates -> "Enter a rate from 0 to 10,000 percent."
        loan.termMonths !in 1..MAX_LOAN_MONTHS -> "Enter from 1 to $MAX_LOAN_MONTHS months."
        loan.dueDay !in 1..31 || loan.reminderDaysBefore !in setOf(1, 3) || loan.monthlyPaymentMinor < 0 || loan.downPaymentMinor < 0 || (loan.reconciledBalanceMinor ?: 0L) < 0 -> "Check the amounts and dates."
        loan.firstDueEpochDay?.let { it < loan.startEpochDay } == true -> "The first due date is before the start."
        loan.planType == LoanPlanType.MONTHLY && loan.monthlyPaymentMinor == 0L -> "Enter the monthly payment."
        loan.planType == LoanPlanType.CUSTOM && loan.customRepayments.isEmpty() -> "Add at least one repayment."
        loan.customRepayments.any { it.dueEpochDay < loan.startEpochDay || it.amountMinor <= 0 } -> "A repayment is before the start, or has no amount."
        loan.planType == LoanPlanType.BALLOON && loan.balloonMinor !in 1 until loan.principalMinor -> "The last payment must be above zero and below the loan."
        loan.purpose != LoanPurpose.CASH && loan.direction == LoanDirection.LENT -> "Only a loan that you took can finance a purchase."
        loan.purpose != LoanPurpose.CASH && loan.cashTreatment == LoanCashTreatment.CURRENT_REMAINDER -> "A financed purchase brings no cash."
        flat && (loan.rateChanges.isNotEmpty() || loan.unpaidInterest == UnpaidInterest.ADDED) -> "A flat-rate loan has one rate, and unpaid interest is kept apart."
        loan.planType == LoanPlanType.OPEN && (loan.annualInterestBps > 0 || loan.rateChanges.isNotEmpty() || loan.fees.isNotEmpty() || loan.purpose != LoanPurpose.CASH) -> "A running account has no interest and no fees."
        loan.rateChanges.any { it.epochDay < loan.startEpochDay || it.annualInterestBps !in rates || it.monthlyPaymentMinor?.let { amount -> amount <= 0 } == true } -> "Check the rate changes."
        loan.rateChanges.distinctBy { it.epochDay }.size != loan.rateChanges.size -> "Two rate changes are on the same day."
        loan.fees.any { it.epochDay < loan.startEpochDay || it.amountMinor <= 0 } -> "A fee is before the start, or has no amount."
        else -> null
    }
}

/**
 * The smallest payment that makes the loan smaller, when an entered payment does not. Null when every entered payment does,
 * and when [saved], the loan as it was before an edit, already had such a payment.
 */
fun smallestLoanPayment(loan: Loan, saved: Loan? = null): Long? {
    if (loan.planType !in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI, LoanPlanType.BALLOON)) return null
    if (saved != null && smallestLoanPayment(saved) != null) return null
    val terms = LoanTerms(loan)
    val owed = loan.reconciledBalanceMinor ?: loan.principalMinor
    val entered = listOf(loan.monthlyPaymentMinor to loan.annualInterestBps) + loan.rateChanges.map { (it.monthlyPaymentMinor ?: 0L) to it.annualInterestBps }
    return entered.filter { (payment, _) -> payment > 0 }.map { (payment, rate) -> payment to terms.monthInterest(owed, rate) + 1L }
        .firstOrNull { (payment, smallest) -> payment < smallest }?.second
}

/** Whether money that the user gave ([moneyOut]) or got makes a running account larger or smaller. */
fun runningEntryKind(loan: Loan, moneyOut: Boolean): LoanEntryKind =
    if (moneyOut == (loan.direction == LoanDirection.LENT)) LoanEntryKind.ADVANCE else LoanEntryKind.REPAYMENT

/** The running account with a person in one currency. There is never more than one. */
fun runningAccount(state: FinanceState, person: String, currency: String): Loan? =
    state.loans.firstOrNull { it.planType == LoanPlanType.OPEN && it.counterparty.trim().equals(person.trim(), true) && referenceCurrency(state, it.account) == currency }
