package com.venusta.app.assistant

import com.venusta.app.data.FinancialAccountType
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.parseMinor
import com.venusta.app.reports.ReportLineType
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import java.time.LocalDate
import java.time.YearMonth

/** One entry of the ledger as the assistant finds it. Amounts are positive hundredths. */
internal data class LedgerEntry(
    /** The record behind the entry, such as "transfer:ID", which the assistant quotes to edit or delete it. */
    val ref: String,
    val date: LocalDate,
    val minuteOfDay: Int?,
    /** What kind of record it is: "loan", "investment", "transfer", "personal expense". */
    val type: String,
    val title: String,
    /** In [currencyCode], like the four parts below. */
    val amountMinor: Long,
    val currencyCode: String,
    val spentMinor: Long,
    val earnedMinor: Long,
    val moneyInMinor: Long,
    val moneyOutMinor: Long,
    val category: String,
    /** The main account's name, or blank. */
    val account: String,
    /** Every own account the entry touches; a transfer has two. */
    val accountIds: Set<String>,
    val counterparty: String,
    /** "GROUP" or "BUSINESS", or null for a personal entry. */
    val scope: String?,
    /** What the user wrote about the record, as they wrote it. */
    val note: String,
    val searchText: String
) {
    /** The words of find_activity's kind, so that an investment or a transfer is never read as an expense. */
    val kind: String get() = if (isSpending) "spending" else if (isIncome) "income" else type
    val isSpending: Boolean get() = spentMinor > 0L
    val isIncome: Boolean get() = earnedMinor > 0L
}

/** Every entry of the ledger, from the same lines that Reports uses: an entry between two currencies is there once in each. */
internal fun ledgerEntries(book: PersonalBook): List<LedgerEntry> {
    val state = book.state
    val transactions = state.transactions.associateBy { it.id }
    val payments = state.loanPayments.associateBy { it.id }
    val loans = state.loans.associateBy { it.id }
    return reportLines(book, ReportQuery(LocalDate.of(1900, 1, 1), LocalDate.of(2200, 12, 31))).map { line ->
        val inGroup = line.id.startsWith("group:") || line.id.startsWith("settlement:")
        val sharedTitle = if (line.id.startsWith("group:")) state.groups.firstOrNull { it.id == line.id.split(':')[1] }
            ?.expenses?.firstOrNull { it.id == line.id.substringAfter(':').substringAfter(':') }?.title else null
        val named = state.financialAccounts.filter { line.accountOrPayer.contains(it.name, ignoreCase = true) }.sortedByDescending { it.name.equals(line.accountOrPayer, ignoreCase = true) }
        val accounts = if (line.type == ReportLineType.TRANSFER) named else named.take(1)
        val onCard = accounts.any { it.type == FinancialAccountType.CREDIT_CARD }
        LedgerEntry(
            ref = when {
                line.parentTransactionId != null -> "transaction:${line.parentTransactionId}"
                line.id.startsWith("loan-down-payment:") -> "loan:${line.id.substringAfter(':')}"
                else -> line.id
            },
            date = line.date, minuteOfDay = line.minuteOfDay,
            type = when (line.type) {
                ReportLineType.EXPENSE -> if (inGroup) "shared expense" else if (onCard) "credit card purchase" else "personal expense"
                ReportLineType.INCOME -> if (inGroup) "shared income" else "personal income"
                ReportLineType.SETTLEMENT -> "group settlement"
                ReportLineType.TRANSFER -> if (onCard) "credit card payment" else "transfer"
                ReportLineType.LOAN_STARTED, ReportLineType.LOAN_PAYMENT -> "loan"
                // A fee or a loss is an expense, not money put in or taken out.
                ReportLineType.INVESTMENT -> if (line.expenseImpactMinor > 0L && line.cashInImpactMinor == 0L) "business expense" else "investment"
            },
            title = sharedTitle ?: line.lineItemDescription.ifBlank { line.category },
            amountMinor = line.amountMinor, currencyCode = line.currencyCode,
            spentMinor = line.expenseImpactMinor, earnedMinor = line.incomeImpactMinor,
            moneyInMinor = line.cashInImpactMinor, moneyOutMinor = line.cashOutImpactMinor,
            category = line.category, account = accounts.firstOrNull()?.name.orEmpty(), accountIds = accounts.map { it.id }.toSet(),
            counterparty = line.accountOrPayer,
            scope = if (inGroup) "GROUP" else if (line.type == ReportLineType.INVESTMENT) "BUSINESS" else null,
            // The user's own words. A report line can hold generated text instead, such as "Principal 96.52 • Interest 13.83".
            note = when {
                line.parentTransactionId != null -> transactions[line.parentTransactionId]?.note.orEmpty()
                line.id.startsWith("loan-payment:") -> payments[line.id.substringAfter(':')]?.note.orEmpty()
                line.id.startsWith("loan") -> loans[line.id.substringAfter(':')]?.note.orEmpty()
                else -> line.note
            },
            searchText = listOf(line.note, line.paymentMethod, line.scope).joinToString("\n")
        )
    }
}

/** Whether the entry contains [text] in any of its words. "2.40" also finds the entry of that amount, since a note may be in another language. */
internal fun LedgerEntry.matches(text: String): Boolean {
    val needle = text.trim()
    val words = listOf(title, counterparty, category, account, searchText).joinToString("\n")
    return words.contains(needle, ignoreCase = true) || (needle.matches(Regex("""\d+([.,]\d{1,2})?""")) && parseMinor(needle) == amountMinor)
}

/** The name of the group that the entry is in, when entries are grouped by category, account, month, day or year. */
internal fun LedgerEntry.groupName(group: String): String = when (group) {
    "day" -> date.toString()
    "month" -> YearMonth.from(date).toString()
    "year" -> date.year.toString()
    "account" -> account.ifBlank { "Unassigned" }
    else -> category.ifBlank { "Uncategorized" }
}
