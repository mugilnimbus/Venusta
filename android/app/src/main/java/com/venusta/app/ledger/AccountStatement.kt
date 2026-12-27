package com.venusta.app.ledger

import java.time.LocalDate
import java.time.YearMonth

/** One change to an account: positive when the account holds more, or when a card or other debt account owes more. */
data class StatementLine(val epochDay: Long, val description: String, val changeMinor: Long)

/** One account for one month: the balance before, the entries in date order, the balance after. In the account's own currency. */
data class AccountStatement(val openingMinor: Long, val lines: List<StatementLine>, val closingMinor: Long)

/** Null when the account is unknown. */
fun accountStatement(book: PersonalBook, accountId: String, month: YearMonth): AccountStatement? {
    if (book.state.financialAccounts.none { it.id == accountId }) return null
    val account = book.own(accountId)
    val sign = if (account.kind == AccountKind.LIABILITY) -1L else 1L
    val days = month.atDay(1).toEpochDay()..month.atEndOfMonth().toEpochDay()
    return AccountStatement(
        openingMinor = book.balance(accountId, month.atDay(1).minusDays(1)),
        lines = book.journal.changes(account).filter { (entry, change) -> entry.epochDay in days && change != 0L }
            .map { (entry, change) -> StatementLine(entry.epochDay, entry.description, sign * change) },
        closingMinor = book.balance(accountId, month.atEndOfMonth())
    )
}
