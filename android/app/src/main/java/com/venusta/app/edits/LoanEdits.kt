package com.venusta.app.edits

import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.ledger.MAX_LOAN_MONTHS
import com.venusta.app.ledger.accountAmount
import com.venusta.app.ledger.historicalLoanPayments
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.loanProblem
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ledger.runningAccount
import com.venusta.app.ledger.runningEntryKind
import com.venusta.app.ledger.smallestLoanPayment
import java.time.LocalDate
import java.util.UUID

/** Loans and their payments. */
class LoanEdits(private val ledger: LedgerWriter) {
    /**
     * Saves a loan as the user entered it. The money that it moves follows from its purpose and its cash history:
     * [availableCashMinor] is the borrowed cash that is still there. Terms with a problem are not saved. Money for a friend
     * who already has a running account goes on that account.
     */
    fun saveLoan(id: String? = null, terms: Loan, paidInstallments: Int = 0, availableCashMinor: Long = terms.principalMinor) {
        val prior = id?.let { loanId -> ledger.state.loans.firstOrNull { it.id == loanId } }
        if (id == null && terms.planType == LoanPlanType.OPEN) runningAccount(ledger.state, terms.counterparty, referenceCurrency(ledger.state, terms.account))?.let { friend ->
            val kind = runningEntryKind(friend, moneyOut = terms.direction == LoanDirection.LENT)
            return saveLoanPayment(friend.id, null, terms.principalMinor, terms.principalMinor, 0L, terms.account, LocalDate.ofEpochDay(terms.startEpochDay), terms.note, kind = kind,
                affectsCashBalance = terms.cashTreatment == LoanCashTreatment.FULL_HISTORY)
        }
        val item = terms.copy(
            id = id ?: UUID.randomUUID().toString(), counterparty = terms.counterparty.trim().take(120), note = terms.note.trim().take(2_000),
            customRepayments = terms.customRepayments.sortedBy { it.dueEpochDay }, rateChanges = terms.rateChanges.sortedBy { it.epochDay },
            balloonMinor = if (terms.planType == LoanPlanType.BALLOON) terms.balloonMinor else 0L,
            reconciledEpochDay = terms.reconciledBalanceMinor?.let { told ->
                prior?.takeIf { it.reconciledBalanceMinor == told }?.reconciledEpochDay ?: LocalDate.now().toEpochDay()
            }
        ).withCash(availableCashMinor)
        val repaid = ledger.state.loanPayments.filter { it.loanId == item.id }.sumOf { it.principalMinor }
        if (loanProblem(item) != null || (item.planType != LoanPlanType.OPEN && item.principalMinor < repaid) || paidInstallments !in 0..MAX_LOAN_MONTHS || availableCashMinor !in 0..item.principalMinor) return
        if (item.fees.any { fee -> fee.account != null && referenceCurrency(ledger.state, fee.account) != referenceCurrency(ledger.state, item.account) }) return
        if (smallestLoanPayment(item, prior) != null) return
        if (item.planType == LoanPlanType.OPEN && runningAccount(ledger.state, item.counterparty, referenceCurrency(ledger.state, item.account))?.id?.let { it != id } == true) return
        val historical = if (id == null) historicalLoanPayments(item, paidInstallments) else emptyList()
        val reclassifiedHistorical = if (id != null) {
            ledger.state.loanPayments.filter { payment ->
                payment.loanId == id && (payment.origin == LoanPaymentOrigin.HISTORICAL_RECONCILIATION || payment.note.startsWith("Historical instalment"))
            }.map { payment ->
                payment.copy(
                    affectsCashBalance = item.cashTreatment == LoanCashTreatment.FULL_HISTORY,
                    origin = LoanPaymentOrigin.HISTORICAL_RECONCILIATION
                )
            }
        } else emptyList()
        val updatedPayments = historical + reclassifiedHistorical
        val operations = buildList {
            add(saved("LOAN", item.id, item))
            updatedPayments.forEach { add(saved("LOAN_PAYMENT", it.id, it)) }
        }
        ledger.update(operations) { current ->
            current.copy(
                loans = listOf(item) + current.loans.filterNot { it.id == item.id },
                loanPayments = updatedPayments + current.loanPayments.filterNot { payment -> updatedPayments.any { it.id == payment.id } }
            )
        }
    }

    /** Changes the name and note of a loan and leaves its plan alone. Returns false when the loan is gone. */
    fun saveDetails(loan: Loan): Boolean {
        if (ledger.state.loans.none { it.id == loan.id }) return false
        ledger.update(listOf(saved("LOAN", loan.id, loan))) { current -> current.copy(loans = current.loans.map { if (it.id == loan.id) loan else it }) }
        return true
    }

    fun deleteLoan(id: String) {
        val operations = buildList {
            add(deleted("LOAN", id))
            ledger.state.loanPayments.filter { it.loanId == id }.forEach { add(deleted("LOAN_PAYMENT", it.id)) }
        }
        ledger.update(operations) { current ->
            current.copy(loans = current.loans.filterNot { it.id == id }, loanPayments = current.loanPayments.filterNot { it.loanId == id })
        }
    }

    /** An edit keeps whether the payment moved cash. A new one does, unless [affectsCashBalance] says that it was before the account was tracked. */
    fun saveLoanPayment(
        loanId: String,
        id: String? = null,
        amountMinor: Long,
        principalMinor: Long,
        interestMinor: Long,
        account: String,
        date: LocalDate,
        note: String,
        scheduledDueEpochDay: Long? = null,
        accountAmountMinor: Long? = null,
        kind: LoanEntryKind = LoanEntryKind.REPAYMENT,
        affectsCashBalance: Boolean = true
    ) {
        val loan = ledger.state.loans.firstOrNull { it.id == loanId } ?: return
        val running = loan.planType == LoanPlanType.OPEN
        if (running && interestMinor != 0L || !running && kind == LoanEntryKind.ADVANCE) return
        val prior = id?.let { paymentId -> ledger.state.loanPayments.firstOrNull { it.id == paymentId } }
        val availablePrincipal = loanOutstandingPrincipal(loan, ledger.state) + (prior?.principalMinor ?: 0L)
        if (amountMinor <= 0 || principalMinor < 0 || interestMinor < 0 || principalMinor + interestMinor != amountMinor || (!running && (principalMinor > availablePrincipal || date.toEpochDay() < loan.startEpochDay))) return
        if (accountAmount(ledger.state, account, referenceCurrency(ledger.state, loan.account), amountMinor, accountAmountMinor) == null) return
        val item = LoanPayment(id ?: UUID.randomUUID().toString(), loanId, amountMinor, principalMinor, interestMinor, account, date.toEpochDay(), note.trim().take(2_000), scheduledDueEpochDay,
            affectsCashBalance = prior?.affectsCashBalance ?: affectsCashBalance, origin = prior?.origin ?: LoanPaymentOrigin.MANUAL,
            accountAmountMinor = accountAmountMinor, kind = kind)
        ledger.update(listOf(saved("LOAN_PAYMENT", item.id, item))) { current ->
            current.copy(loanPayments = listOf(item) + current.loanPayments.filterNot { it.id == item.id })
        }
    }

    fun deleteLoanPayment(id: String) {
        ledger.update(listOf(deleted("LOAN_PAYMENT", id))) { current ->
            current.copy(loanPayments = current.loanPayments.filterNot { it.id == id })
        }
    }
}

/** Only borrowed cash reaches the account. A financed purchase takes its down payment from it. */
private fun Loan.withCash(availableCashMinor: Long): Loan {
    val cash = when {
        purpose != LoanPurpose.CASH || cashTreatment == LoanCashTreatment.LIABILITY_ONLY -> 0L
        cashTreatment == LoanCashTreatment.FULL_HISTORY -> principalMinor
        else -> availableCashMinor
    }
    val change = when {
        purpose != LoanPurpose.CASH -> if (cashTreatment == LoanCashTreatment.FULL_HISTORY) -downPaymentMinor else 0L
        direction == LoanDirection.BORROWED -> cash
        else -> -cash
    }
    return copy(initialCashImpactMinor = cash, initialAccountChangeMinor = change)
}
