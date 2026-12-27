package com.venusta.app.ledger

import com.venusta.app.data.AccountNature
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Investment
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import java.time.YearMonth

/**
 * Account balances and monthly statements (docs/MONEY_MODEL.md). Both come from the one list of
 * [accountMovements], so a statement always ends on the balance the app shows.
 */

/** One record's change to one account: positive when the account holds more, or when a card or other debt account owes more. */
data class AccountMovement(
    val accountId: String,
    val epochDay: Long,
    val description: String,
    val changeMinor: Long,
    val minuteOfDay: Int? = null
)

/** One account for one month: the balance before, the entries in date order, the balance after. In the account's own currency. */
data class AccountStatement(val openingMinor: Long, val lines: List<AccountMovement>, val closingMinor: Long)

/** The account a record names: by ID, then by name ignoring case. */
internal fun FinanceState.accountNamed(reference: String): FinancialAccount? =
    financialAccounts.firstOrNull { it.id == reference } ?: financialAccounts.firstOrNull { it.name.equals(reference, true) }

/** Every change that a saved record makes to an account, whatever the account's tracking start. */
fun accountMovements(state: FinanceState): List<AccountMovement> = buildList {
    val accounts = hashMapOf<String, FinancialAccount?>()
    fun account(reference: String) = accounts.getOrPut(reference) { state.accountNamed(reference) }

    /** [moneyIn] is positive when money arrives in the account, and negative when it leaves. */
    fun move(reference: String, epochDay: Long, moneyIn: Long, description: String, minuteOfDay: Int? = null) {
        val account = account(reference)
        val change = if (account?.nature == AccountNature.LIABILITY) -moneyIn else moneyIn
        add(AccountMovement(account?.id ?: reference, epochDay, description.trim(), change, minuteOfDay))
    }
    fun signed(type: TransactionType, amount: Long) = if (type == TransactionType.INCOME) amount else -amount

    state.transactions.forEach { move(it.account, it.epochDay, signed(it.type, it.amountMinor), it.note.ifBlank { it.category }, it.minuteOfDay) }
    state.transfers.forEach { transfer ->
        // Between currencies the destination receives its own amount; without one, the transfer moves nothing yet.
        val received = transferReceivedMinor(state, transfer) ?: return@forEach
        val description = transfer.note.ifBlank { "Transfer" }
        move(transfer.fromAccount, transfer.epochDay, -transfer.amountMinor, description)
        move(transfer.toAccount, transfer.epochDay, received, description)
    }
    state.groups.forEach { group ->
        val ownerUserId = group.memberAccounts.firstOrNull { it.displayName == state.ownerName }?.userId
        fun isOwner(name: String, userId: String?) = userId?.let { it == ownerUserId } ?: (name == state.ownerName)
        group.expenses.filter { isOwner(it.paidBy, it.paidByUserId) }.forEach {
            move(it.account, it.epochDay, signed(it.type, it.amountMinor), it.title.ifBlank { it.category })
        }
        group.settlements.forEach {
            val moneyIn = if (isOwner(it.from, it.fromUserId)) -it.amountMinor else if (isOwner(it.to, it.toUserId)) it.amountMinor else return@forEach
            move(settlementAccountId(state, it), it.epochDay, moneyIn, "Settlement: ${it.from} paid ${it.to}")
        }
    }
    val loans = state.loans.associateBy { it.id }
    state.loans.forEach { move(it.account, it.startEpochDay, it.initialAccountChangeMinor, loanName(it)) }
    state.loanPayments.filter { it.affectsCashBalance }.forEach { payment ->
        val loan = loans[payment.loanId] ?: return@forEach
        move(payment.account, payment.epochDay, if (loan.direction == LoanDirection.BORROWED) -payment.amountMinor else payment.amountMinor, "Payment: ${loanName(loan)}")
    }
    state.investmentEntries.forEach { entry ->
        val moneyIn = investmentPersonalCashImpact(entry)
        if (moneyIn != 0L) move(entry.personalAccountId ?: return@forEach, entry.epochDay, moneyIn,
            "${entry.type.label}: ${state.investments.firstOrNull { it.id == entry.investmentId }?.name ?: "Investment"}")
    }
}

private fun loanName(loan: Loan): String =
    if (loan.direction == LoanDirection.BORROWED) "Loan from ${loan.counterparty}" else "Loan to ${loan.counterparty}"

/** The balance of every account at the end of [asOf]. Records before an account's tracking start do not count: its opening balance already holds them. */
fun accountBalances(state: FinanceState, asOf: LocalDate = LocalDate.now()): Map<String, Long> {
    val balances = state.financialAccounts.associateTo(linkedMapOf()) { it.id to it.openingBalanceMinor }
    val starts = state.financialAccounts.associate { it.id to it.openingEpochDay }
    accountMovements(state).forEach {
        if (it.epochDay <= asOf.toEpochDay() && it.epochDay >= (starts[it.accountId] ?: Long.MIN_VALUE)) balances.merge(it.accountId, it.changeMinor, Long::plus)
    }
    // Records may name an account by its name, so its balance is found by that name too.
    val references = state.transactions.map { it.account } + state.transfers.flatMap { listOf(it.fromAccount, it.toAccount) } +
        state.loans.map { it.account } + state.loanPayments.map { it.account }
    references.distinct().forEach { reference -> state.accountNamed(reference)?.let { balances[reference] = balances.getValue(it.id) } }
    return balances.toSortedMap()
}

/** One account's month. The opening balance is an entry on the tracking start; it takes in the older records. Null when the account is unknown. */
fun accountStatement(state: FinanceState, accountId: String, month: YearMonth): AccountStatement? {
    val account = state.financialAccounts.firstOrNull { it.id == accountId } ?: return null
    val movements = accountMovements(state).filter { it.accountId == accountId && it.changeMinor != 0L }
    val start = account.openingEpochDay
    val older = if (start == null) 0L else movements.filter { it.epochDay < start }.sumOf { it.changeMinor }
    val opening = AccountMovement(accountId, start ?: firstRecordDay(state) ?: 0L, "Opening balance: ${account.name}", account.openingBalanceMinor - older)
    val entries = listOf(opening).filter { it.changeMinor != 0L } + movements.sortedWith(compareBy(nullsLast()) { it.minuteOfDay })
    val lines = entries.sortedBy { it.epochDay }.filter { YearMonth.from(LocalDate.ofEpochDay(it.epochDay)) == month }
    val before = entries.filter { it.epochDay < month.atDay(1).toEpochDay() }.sumOf { it.changeMinor }
    return AccountStatement(before, lines, before + lines.sumOf { it.changeMinor })
}

/** The earliest day of any record that moves money, or null when there is none. Used as the opening day of an account without one. */
internal fun firstRecordDay(state: FinanceState): Long? = (
    state.transactions.map { it.epochDay } + state.transfers.map { it.epochDay } +
        state.groups.flatMap { group -> group.expenses.map { it.epochDay } + group.settlements.map { it.epochDay } } +
        state.loans.map { it.startEpochDay } + state.loanPayments.map { it.epochDay } + state.investmentEntries.map { it.epochDay }
    ).minOrNull()
