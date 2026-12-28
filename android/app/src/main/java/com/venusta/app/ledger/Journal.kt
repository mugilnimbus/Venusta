package com.venusta.app.ledger

import java.time.LocalDate

/** The five kinds of account (docs/MONEY_MODEL.md section 3). */
enum class AccountKind { ASSET, LIABILITY, INCOME, EXPENSE, EQUITY }

/** What an account stands for. Two postings with the same key and currency are in the same account. */
sealed interface AccountKey {
    /** A bank account, cash, card or wallet of the user, by its ID. */
    data class Own(val accountId: String) : AccountKey
    data class LoanWith(val loanId: String) : AccountKey
    /** What one member of a shared group owes the user (positive) or is owed (negative). */
    data class Member(val groupId: String, val name: String) : AccountKey
    /** The cost of an investment that is still held. */
    data class Holding(val investmentId: String) : AccountKey
    data class Category(val name: String) : AccountKey
    data class DownPayment(val loanId: String) : AccountKey
    data class LoanInterest(val loanId: String) : AccountKey
    data class LoanFees(val loanId: String) : AccountKey
    data class Dividends(val investmentId: String) : AccountKey
    data class OwnerSalary(val investmentId: String) : AccountKey
    data class InvestmentGain(val investmentId: String) : AccountKey
    data class InvestmentFees(val investmentId: String) : AccountKey
    /** Money and debts from before the user tracked them, and what a financed purchase bought. */
    data object StartingPosition : AccountKey
    data object CurrencyExchange : AccountKey
    /** Money that an own account paid or received in another currency, while the amount in its own currency is not entered. */
    data class AwaitingAmount(val accountId: String) : AccountKey
}

/** One account in one currency. [liquid] marks money that can be used now. */
data class LedgerAccount(val key: AccountKey, val kind: AccountKind, val currency: String, val liquid: Boolean = false)

/** One side of an entry. Money arriving in the account is positive. [detail] names the item of a split receipt. */
data class Posting(val account: LedgerAccount, val amountMinor: Long, val detail: String = "")

enum class RecordKind { OPENING, TRANSACTION, TRANSFER, GROUP_ENTRY, SETTLEMENT, LOAN, LOAN_RECONCILIATION, LOAN_PAYMENT, LOAN_FEE, LOAN_INTEREST_ADDED, INVESTMENT_ENTRY }

/** The saved record behind an entry. */
data class RecordRef(val kind: RecordKind, val id: String, val groupId: String? = null)

/** One event on one day. Its postings add up to zero in each currency (M-01). */
data class JournalEntry(
    val record: RecordRef,
    val epochDay: Long,
    val description: String,
    val postings: List<Posting>,
    val minuteOfDay: Int? = null
) {
    init {
        postings.groupBy { it.account.currency }.forEach { (currency, side) ->
            require(side.sumExact { it.amountMinor } == 0L) { "The $currency postings of $record do not add up to zero" }
        }
    }
}

/** Every entry of one book. All balances are sums of its postings (M-04). */
class Journal(val entries: List<JournalEntry>) {
    private class Dated(val entry: JournalEntry, val posting: Posting)

    private val byAccount: Map<LedgerAccount, List<Dated>> =
        entries.flatMap { entry -> entry.postings.map { Dated(entry, it) } }.groupBy { it.posting.account }
    private val byRecord: Map<RecordRef, JournalEntry> by lazy { entries.associateBy { it.record } }

    val accounts: Set<LedgerAccount> get() = byAccount.keys

    fun entryOf(record: RecordRef): JournalEntry? = byRecord[record]

    /** The balance at the end of [day]; without a day, of everything recorded. */
    fun balance(account: LedgerAccount, day: LocalDate = LocalDate.MAX): Long =
        byAccount[account].orEmpty().filter { it.entry.epochDay <= day.toEpochDay() }.sumExact { it.posting.amountMinor }

    /** The entries that touch [account] in the order of their days, each with its change to the account. */
    fun changes(account: LedgerAccount): List<Pair<JournalEntry, Long>> =
        byAccount[account].orEmpty().groupBy({ it.entry }, { it.posting.amountMinor }).map { (entry, amounts) -> entry to amounts.sumExact { it } }
            .sortedWith(
                compareBy<Pair<JournalEntry, Long>> { it.first.epochDay }
                    .thenBy { it.first.record.kind != RecordKind.OPENING }.thenBy(nullsLast()) { it.first.minuteOfDay }
            )
}

/** A sum that fails on overflow instead of giving a wrong amount. */
internal inline fun <T> Iterable<T>.sumExact(amount: (T) -> Long): Long = fold(0L) { total, item -> Math.addExact(total, amount(item)) }
