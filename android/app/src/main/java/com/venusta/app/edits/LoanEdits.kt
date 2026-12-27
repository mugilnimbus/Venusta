package com.venusta.app.edits

import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanInterestMode
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.ledger.historicalLoanPayments
import com.venusta.app.ledger.accountAmount
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.referenceCurrency
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Loans and their payments. */
class LoanEdits(private val ledger: LedgerWriter) {
    fun saveLoan(
        id: String? = null,
        counterparty: String,
        direction: LoanDirection,
        principalMinor: Long,
        account: String,
        startDate: LocalDate,
        planType: LoanPlanType,
        annualInterestBps: Int,
        termMonths: Int,
        dueDay: Int,
        monthlyPaymentMinor: Long,
        note: String,
        firstDueDate: LocalDate,
        reminderDaysBefore: Int,
        customRepayments: List<PlannedLoanPayment>,
        paidInstallments: Int = 0,
        cashTreatment: LoanCashTreatment = LoanCashTreatment.FULL_HISTORY,
        currentlyAvailableCashMinor: Long = principalMinor,
        reconciledBalanceMinor: Long? = null,
        purpose: LoanPurpose = LoanPurpose.CASH,
        downPaymentMinor: Long = 0,
        interestMode: LoanInterestMode = LoanInterestMode.KNOWN_RATE
    ) {
        val cleanCounterparty = counterparty.trim()
        val priorLoan = id?.let { loanId -> ledger.state.loans.firstOrNull { it.id == loanId } }
        val alreadyRepaid = id?.let { loanId -> ledger.state.loanPayments.filter { it.loanId == loanId }.sumOf { it.principalMinor } } ?: 0L
        if (cleanCounterparty.isBlank() || principalMinor <= 0 || principalMinor < alreadyRepaid || annualInterestBps !in 0..1_000_000 || termMonths !in 1..1_200 || dueDay !in 1..31 || monthlyPaymentMinor < 0 || reminderDaysBefore !in setOf(1, 3) || paidInstallments !in 0..1_200 || firstDueDate.isBefore(startDate)) return
        if (currentlyAvailableCashMinor !in 0..principalMinor || reconciledBalanceMinor?.let { it < 0 } == true || downPaymentMinor < 0) return
        if (purpose != LoanPurpose.CASH && direction != LoanDirection.BORROWED) return
        if (purpose != LoanPurpose.CASH && cashTreatment == LoanCashTreatment.CURRENT_REMAINDER) return
        if (planType == LoanPlanType.CUSTOM && customRepayments.isEmpty()) return
        if (customRepayments.any { it.dueEpochDay < startDate.toEpochDay() || it.amountMinor <= 0 }) return
        val unsignedCashImpact = when {
            purpose != LoanPurpose.CASH -> 0L
            cashTreatment == LoanCashTreatment.FULL_HISTORY -> principalMinor
            cashTreatment == LoanCashTreatment.LIABILITY_ONLY -> 0L
            else -> currentlyAvailableCashMinor
        }
        val initialAccountChange = when {
            purpose != LoanPurpose.CASH && cashTreatment == LoanCashTreatment.FULL_HISTORY -> -downPaymentMinor
            purpose != LoanPurpose.CASH -> 0L
            direction == LoanDirection.BORROWED -> unsignedCashImpact
            else -> -unsignedCashImpact
        }
        val reconciliationDate = reconciledBalanceMinor?.let {
            priorLoan?.takeIf { prior -> prior.reconciledBalanceMinor == reconciledBalanceMinor }?.reconciledEpochDay
                ?: LocalDate.now().toEpochDay()
        }
        val item = Loan(
            id = id ?: UUID.randomUUID().toString(), counterparty = cleanCounterparty.take(120), direction = direction,
            principalMinor = principalMinor, account = account, startEpochDay = startDate.toEpochDay(), planType = planType,
            annualInterestBps = annualInterestBps, termMonths = termMonths, dueDay = dueDay,
            interestMode = interestMode,
            monthlyPaymentMinor = monthlyPaymentMinor, note = note.trim().take(2_000),
            firstDueEpochDay = firstDueDate.toEpochDay(), reminderDaysBefore = reminderDaysBefore,
            customRepayments = customRepayments.sortedBy { it.dueEpochDay },
            cashTreatment = cashTreatment, initialCashImpactMinor = unsignedCashImpact,
            reconciledBalanceMinor = reconciledBalanceMinor, reconciledEpochDay = reconciliationDate,
            purpose = purpose, downPaymentMinor = downPaymentMinor, initialAccountChangeMinor = initialAccountChange
        )
        val historical = if (id == null) historicalLoanPayments(item, paidInstallments) else emptyList()
        val reclassifiedHistorical = if (id != null) {
            ledger.state.loanPayments.filter { payment ->
                payment.loanId == id && (payment.origin == LoanPaymentOrigin.HISTORICAL_RECONCILIATION || payment.note.startsWith("Historical instalment"))
            }.map { payment ->
                payment.copy(
                    affectsCashBalance = cashTreatment == LoanCashTreatment.FULL_HISTORY,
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
        accountAmountMinor: Long? = null
    ) {
        val loan = ledger.state.loans.firstOrNull { it.id == loanId } ?: return
        val priorPrincipal = id?.let { paymentId -> ledger.state.loanPayments.firstOrNull { it.id == paymentId }?.principalMinor } ?: 0L
        val availablePrincipal = loanOutstandingPrincipal(loan, ledger.state) + priorPrincipal
        if (amountMinor <= 0 || principalMinor < 0 || interestMinor < 0 || principalMinor + interestMinor != amountMinor || principalMinor > availablePrincipal || date.toEpochDay() < loan.startEpochDay) return
        if (accountAmount(ledger.state, account, referenceCurrency(ledger.state, loan.account), amountMinor, accountAmountMinor) == null) return
        val item = LoanPayment(id ?: UUID.randomUUID().toString(), loanId, amountMinor, principalMinor, interestMinor, account, date.toEpochDay(), note.trim().take(2_000), scheduledDueEpochDay,
            accountAmountMinor = accountAmountMinor)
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
