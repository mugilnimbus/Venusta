package com.venusta.app.ledger

import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanDirection
import java.time.LocalDate

/**
 * The totals of docs/MONEY_MODEL.md section 11 for one day and one [currency]. Money in another currency has figures of its
 * own and is never added in (M-12). Shared groups and investments are in the home currency.
 */
class Figures(private val book: PersonalBook, private val today: LocalDate, private val currency: String = book.home) {
    private val state = book.state
    private val balances = book.journal.accounts.filter { it.currency == currency && (it.kind == AccountKind.ASSET || it.kind == AccountKind.LIABILITY) }
        .associateWith { book.journal.balance(it, today) }
    private val loans = state.loans.filter { book.loanAccount(it).currency == currency }

    val investments: List<InvestmentSummary> = if (currency == book.home) investmentSummaries(book, today) else emptyList()

    /** Money available to use now. */
    val available: Long = balances.filterKeys { it.liquid }.values.sumExact { it }

    val loanDebt: Long = loansOf(LoanDirection.BORROWED)
    val loansOwedToUser: Long = loansOf(LoanDirection.LENT)

    /** What the user is owed (positive) or owes (negative) in each group. */
    private val groupPositions: List<Long> = balances.filterKeys { it.key is AccountKey.Member }.entries
        .groupBy({ (it.key.key as AccountKey.Member).groupId }, { it.value }).values.map { members -> members.sumExact { it } }
    val groupsOweUser: Long = groupPositions.filter { it > 0 }.sumExact { it }
    val groupDebt: Long = -groupPositions.filter { it < 0 }.sumExact { it }

    /** What other people owe the user. The user's own debts are not taken off. */
    val owedToUser: Long = groupsOweUser + loansOwedToUser

    val cardDebt: Long = state.financialAccounts.filter { it.active && it.type == FinancialAccountType.CREDIT_CARD && book.own(it.id).currency == currency }
        .sumExact { book.balance(it.id, today).coerceAtLeast(0L) }
    val debt: Long = groupDebt + loanDebt + cardDebt

    /** Everything owned minus everything owed, with loans including their interest so far and investments at their latest value. */
    val netWorth: Long = balances.values.sumExact { it } +
        loans.sumExact { loan -> loanAccruedInterest(loan, state, today).let { if (loan.direction == LoanDirection.BORROWED) -it else it } } +
        investments.sumExact { it.currentValueMinor - balances.getOrDefault(book.holding(it.investment.id), 0L) }

    val cycle: MonthlyCycle = monthlyCycle(today, state.monthStartDay)
    private val ownAssetPostings = book.journal.entries.filter { it.epochDay in cycle.start.toEpochDay()..today.toEpochDay() }
        .map { entry -> entry.postings.filter { it.account.key is AccountKey.Own && it.account.kind == AccountKind.ASSET } }

    /** Everything that left the user's asset accounts in this cycle, transfers included. */
    val accountOut: Long = ownAssetPostings.sumExact(::outflow)

    /** What this cycle needed and still needs from the user's money. Transfers between own asset accounts need nothing. */
    val cashRequirement: CycleCashRequirement = run {
        val paid = ownAssetPostings.filter { postings -> postings.none { it.amountMinor > 0 } }.sumExact(::outflow)
        val instalments = loans.filter { it.direction == LoanDirection.BORROWED }.flatMap { plannedLoanPayments(it, state, cycle.endInclusive) }
        val scheduled = state.scheduledPayments.filter { book.own(it.account).currency == currency }
            .flatMap { payment -> scheduledOccurrencesThrough(payment, cycle.endInclusive).map { payment.amountMinor } }
        val loanDue = instalments.sumExact { it.amountMinor }
        val scheduledDue = scheduled.sumExact { it }
        val stillDue = loanDue + scheduledDue + groupDebt
        CycleCashRequirement(
            cycle = cycle, paidSoFarMinor = paid,
            loanPaymentsDueMinor = loanDue, scheduledPaymentsDueMinor = scheduledDue, groupAmountsOwedMinor = groupDebt,
            stillDueMinor = stillDue, expectedOutgoMinor = paid + stillDue, availableAfterCommitmentsMinor = available - stillDue,
            dueOccurrenceCount = instalments.size + scheduled.size + if (groupDebt > 0L) 1 else 0
        )
    }

    private fun loansOf(direction: LoanDirection): Long =
        loans.map { loanStanding(it, state, today) }.filter { it.direction == direction }.sumExact { it.owedMinor }

    private fun outflow(postings: List<Posting>): Long = -postings.filter { it.amountMinor < 0 && it.account.currency == currency }.sumExact { it.amountMinor }
}
