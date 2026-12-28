package com.venusta.app.ledger

import com.venusta.app.data.Loan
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

/** Every entry of one loan with what is owed after it, the oldest first. Positive is owed in the direction of the loan. */
fun loanStatement(book: PersonalBook, loan: Loan): List<LoanStatementLine> {
    val account = book.loanAccount(loan)
    val sign = if (account.kind == AccountKind.LIABILITY) -1L else 1L
    var owed = 0L
    return Journal(book.loan(loan)).changes(account).filter { (_, change) -> change != 0L }.map { (entry, change) ->
        owed += sign * change
        LoanStatementLine(entry, sign * change, owed)
    }
}

data class LoanStatementLine(val entry: JournalEntry, val changeMinor: Long, val owedMinor: Long)
