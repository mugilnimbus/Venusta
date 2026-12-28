package com.venusta.app.reports

import com.venusta.app.data.FriendGroup
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.ledger.AccountKey
import com.venusta.app.ledger.AccountKind
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.Posting
import com.venusta.app.ledger.RecordKind
import com.venusta.app.ledger.RecordRef
import com.venusta.app.ledger.currentName
import com.venusta.app.ledger.sumExact
import java.time.LocalDate
import kotlin.math.abs

enum class ReportScopeType { ALL, PERSONAL, SHARED_GROUP, EXPENSE_SET }
enum class ReportMeasure { ECONOMIC, CASH_FLOW }

data class ReportQuery(
    val start: LocalDate,
    val endInclusive: LocalDate,
    val scopeType: ReportScopeType = ReportScopeType.ALL,
    val scopeId: String? = null,
    val category: String? = null,
    val measure: ReportMeasure = ReportMeasure.ECONOMIC,
    /** Only entries that moved money in these own accounts. Empty means every account. */
    val accountIds: Set<String> = emptySet()
)

enum class ReportLineType { EXPENSE, INCOME, SETTLEMENT, TRANSFER, LOAN_STARTED, LOAN_PAYMENT, INVESTMENT }

data class ReportLine(
    val id: String,
    val date: LocalDate,
    val scope: String,
    val type: ReportLineType,
    val category: String,
    val accountOrPayer: String,
    /** In [currencyCode], like every impact. */
    val amountMinor: Long,
    val currencyCode: String,
    val incomeImpactMinor: Long = 0,
    val expenseImpactMinor: Long = 0,
    /** Home Spent excludes report-only losses such as a realised investment loss. */
    val spendingImpactMinor: Long = expenseImpactMinor,
    /** Money into and out of the chosen accounts, or of all liquid accounts when none is chosen. A transfer between two of them is zero. */
    val cashInImpactMinor: Long = 0,
    val cashOutImpactMinor: Long = 0,
    val cashFlowCategory: String = category,
    val note: String,
    val attachmentNames: List<String> = emptyList(),
    val minuteOfDay: Int? = null,
    val paymentMethod: String = "",
    val parentTransactionId: String? = null,
    val lineItemDescription: String = "",
    /** The user's own accounts that the entry moved money in, the paying one first. Empty when someone else paid. */
    val accountIds: List<String> = emptyList()
)

fun ReportLine.categoryFor(measure: ReportMeasure): String = if (measure == ReportMeasure.CASH_FLOW) cashFlowCategory else category
fun ReportLine.inflowFor(measure: ReportMeasure): Long = if (measure == ReportMeasure.CASH_FLOW) cashInImpactMinor else incomeImpactMinor
fun ReportLine.outflowFor(measure: ReportMeasure): Long = if (measure == ReportMeasure.CASH_FLOW) cashOutImpactMinor else expenseImpactMinor

/**
 * The entries of a report. What each one earned, spent and moved comes from its postings. An entry that moved money in two
 * currencies has one line for each of them, with the same ID, so that every line adds up in its own currency (M-12).
 */
fun reportLines(book: PersonalBook, query: ReportQuery): List<ReportLine> = ReportBuilder(book, query).lines()
    .filter { line -> query.accountIds.isEmpty() || line.accountIds.any { it in query.accountIds } }
    .filter { line -> query.category.isNullOrBlank() || line.categoryFor(query.measure).equals(query.category, ignoreCase = true) }
    .sortedWith(compareBy<ReportLine> { it.date }.thenBy { it.id })

/** What postings in one currency earned, spent and moved. [isMoney] picks the accounts whose changes are cash in or out. */
private class Impact(postings: List<Posting>, isMoney: (Posting) -> Boolean) {
    private val earned = -postings.filter { it.account.kind == AccountKind.INCOME }.sumExact { it.amountMinor }
    val income = earned.coerceAtLeast(0L)
    val spending = postings.filter { it.account.kind == AccountKind.EXPENSE }.sumExact { it.amountMinor }
    /** A realised loss is a cost in reports, but it is not money that was spent. */
    val expense = spending + (-earned).coerceAtLeast(0L)
    val cash = postings.filter(isMoney).sumExact { it.amountMinor }
}

private fun ownAccounts(postings: List<Posting>): List<String> =
    postings.sortedBy { it.amountMinor }.mapNotNull { (it.account.key as? AccountKey.Own)?.accountId }.distinct()

private fun ReportLine.with(impact: Impact) = copy(
    incomeImpactMinor = impact.income, expenseImpactMinor = impact.expense, spendingImpactMinor = impact.spending,
    cashInImpactMinor = impact.cash.coerceAtLeast(0L), cashOutImpactMinor = (-impact.cash).coerceAtLeast(0L)
)

private class ReportBuilder(private val book: PersonalBook, private val query: ReportQuery) {
    private val state = book.state
    private val days = query.start.toEpochDay()..query.endInclusive.toEpochDay()

    fun lines(): List<ReportLine> = when (query.scopeType) {
        ReportScopeType.ALL -> personal() + state.groups.flatMap(::ownPartOf)
        ReportScopeType.PERSONAL -> personal()
        ReportScopeType.EXPENSE_SET -> transactions()
        // The accounts are the user's own, so a group report about them shows the user's part.
        ReportScopeType.SHARED_GROUP -> state.groups.filter { it.id == query.scopeId }.flatMap(if (query.accountIds.isEmpty()) ::wholeGroup else ::ownPartOf)
    }

    /** Chosen accounts count in full, also a credit card. A transfer to an account that is not chosen is then money out. */
    private fun isMoney(posting: Posting): Boolean =
        if (query.accountIds.isEmpty()) posting.account.liquid else (posting.account.key as? AccountKey.Own)?.let { it.accountId in query.accountIds } == true

    private fun impact(postings: List<Posting>) = Impact(postings, ::isMoney)

    private fun personal() = transactions() + investments() + transfers() + loans() + loanPayments() + loanCosts()

    private fun postings(kind: RecordKind, id: String, groupId: String? = null): List<Posting> =
        book.journal.entryOf(RecordRef(kind, id, groupId))?.postings.orEmpty()

    /**
     * [entry] with what [postings] did in its currency, and a line for the own account when that holds another currency.
     * With chosen accounts, a currency in which none of them moved and nothing was earned or spent has no line.
     */
    private fun split(entry: ReportLine, postings: List<Posting>, flowCategory: (cash: Long) -> String = { entry.cashFlowCategory }): List<ReportLine> {
        val line = entry.copy(accountIds = ownAccounts(postings))
        val sides = postings.groupBy { it.account.currency }
        val main = impact(sides[line.currencyCode].orEmpty())
        val lines = listOf(line.with(main).copy(cashFlowCategory = flowCategory(main.cash))) + sides.filterKeys { it != line.currencyCode }.map { (currency, side) ->
            val other = impact(side)
            line.copy(amountMinor = abs(side.filter { it.account.key is AccountKey.Own }.sumExact { it.amountMinor }), currencyCode = currency)
                .with(other).copy(cashFlowCategory = flowCategory(other.cash))
        }
        return lines.filter { query.accountIds.isEmpty() || it.incomeImpactMinor != 0L || it.expenseImpactMinor != 0L || sides[it.currencyCode].orEmpty().any(::isMoney) }
    }

    /** A receipt split by category gives one line for each item. */
    private fun transactions(): List<ReportLine> = state.transactions.filter {
        it.epochDay in days && when (query.scopeType) {
            ReportScopeType.EXPENSE_SET -> it.expenseSetId == query.scopeId
            ReportScopeType.PERSONAL -> it.expenseSetId == null
            else -> true
        }
    }.flatMap { item ->
        val (categories, money) = postings(RecordKind.TRANSACTION, item.id).partition { it.account.key is AccountKey.Category }
        val setName = item.expenseSetId?.let { id -> state.expenseSets.firstOrNull { it.id == id }?.name }
        categories.mapIndexed { index, posting ->
            val part = item.lineItems.getOrNull(index)?.takeIf { categories.size == item.lineItems.size && it.amountMinor == abs(posting.amountMinor) }
            ReportLine(
                id = "personal:${item.id}" + part?.let { ":item:${it.id}" }.orEmpty(), date = LocalDate.ofEpochDay(item.epochDay), scope = setName ?: "Personal",
                type = if (item.type == TransactionType.EXPENSE) ReportLineType.EXPENSE else ReportLineType.INCOME,
                category = part?.category ?: item.category, accountOrPayer = state.accountName(item.account),
                amountMinor = abs(posting.amountMinor), currencyCode = posting.account.currency,
                note = if (part == null) item.note else "${item.note.ifBlank { item.category }} • ${part.description}",
                attachmentNames = if (index == 0) item.attachments.map { it.fileName } else emptyList(),
                minuteOfDay = item.minuteOfDay, paymentMethod = item.paymentMethod,
                parentTransactionId = item.id, lineItemDescription = part?.description.orEmpty(), accountIds = ownAccounts(money)
            ).with(impact(listOf(posting) + money.map { it.copy(amountMinor = -posting.amountMinor) }))
        }
    }

    /** Only entries that touch the user's own money or result. The rest is in the report of the business. */
    private fun investments(): List<ReportLine> = state.investmentEntries.filter { it.epochDay in days }.flatMap { entry ->
        val investment = state.investments.firstOrNull { it.id == entry.investmentId } ?: return@flatMap emptyList()
        val postings = postings(RecordKind.INVESTMENT_ENTRY, entry.id).ifEmpty { return@flatMap emptyList() }
        split(ReportLine(
            id = "investment:${entry.id}", date = LocalDate.ofEpochDay(entry.epochDay), scope = investment.name,
            type = ReportLineType.INVESTMENT, category = entry.type.label,
            accountOrPayer = entry.personalAccountId?.let(state::accountName).orEmpty(), amountMinor = entry.amountMinor, currencyCode = book.home,
            note = entry.note, attachmentNames = entry.attachments.map { it.fileName }
        ), postings)
    }

    private fun transfers(): List<ReportLine> = state.transfers.filter { it.epochDay in days }.flatMap { transfer ->
        split(ReportLine(
            id = "transfer:${transfer.id}", date = LocalDate.ofEpochDay(transfer.epochDay), scope = "Personal",
            type = ReportLineType.TRANSFER, category = "Transfer",
            accountOrPayer = "${state.accountName(transfer.fromAccount)} → ${state.accountName(transfer.toAccount)}",
            amountMinor = transfer.amountMinor, currencyCode = book.own(transfer.fromAccount).currency,
            note = transfer.note
        ), postings(RecordKind.TRANSFER, transfer.id)) { cash ->
            when {
                cash == 0L -> "Internal transfer"
                query.accountIds.isEmpty() -> if (cash < 0L) "Transfer from available cash" else "Transfer into available cash"
                else -> if (cash < 0L) "Transfer to another account" else "Transfer from another account"
            }
        }
    }

    /** The principal is one line, and the down payment of a financed purchase is another, because only that is spending. */
    private fun loans(): List<ReportLine> = state.loans.filter { it.startEpochDay in days }.flatMap { loan ->
        val (downPayment, principal) = postings(RecordKind.LOAN, loan.id).partition { it.account.key is AccountKey.DownPayment }
        val start = impact(principal)
        val currency = book.loanAccount(loan).currency
        val party = "${state.accountName(loan.account)} • ${loan.counterparty}"
        val line = ReportLine(
            id = "loan:${loan.id}", date = LocalDate.ofEpochDay(loan.startEpochDay), scope = "Loans",
            type = ReportLineType.LOAN_STARTED,
            category = if (loan.purpose == LoanPurpose.CASH) {
                if (loan.direction == LoanDirection.BORROWED) "Borrowed principal" else "Lent principal"
            } else loan.purpose.label,
            accountOrPayer = party, amountMinor = loan.principalMinor, currencyCode = currency,
            cashFlowCategory = when {
                start.cash > 0L && loan.direction == LoanDirection.BORROWED -> "Loan proceeds"
                start.cash < 0L && loan.direction == LoanDirection.LENT -> "Principal lent"
                start.cash < 0L -> "${loan.purpose.label} initial payment"
                else -> "Loan setup"
            },
            note = if (loan.purpose == LoanPurpose.CASH) "Principal only; not income or spending. ${loan.note}".trim()
            else "Financed principal became debt and was not added as cash. ${loan.note}".trim(),
            accountIds = ownAccounts(principal)
        ).with(start)
        listOf(line) + downPayment.map { posting ->
            ReportLine(
                id = "loan-down-payment:${loan.id}", date = LocalDate.ofEpochDay(loan.startEpochDay), scope = "Loans",
                type = ReportLineType.EXPENSE, category = "${loan.purpose.label} down payment",
                accountOrPayer = party, amountMinor = posting.amountMinor, currencyCode = currency,
                note = "Initial payment recorded when this financed purchase was added.", accountIds = ownAccounts(principal)
            ).with(impact(listOf(posting)))
        }
    }

    private fun loanPayments(): List<ReportLine> = state.loanPayments.filter { it.epochDay in days }.flatMap { payment ->
        val loan = state.loans.firstOrNull { it.id == payment.loanId } ?: return@flatMap emptyList()
        val borrowed = loan.direction == LoanDirection.BORROWED
        val parts = "Principal ${minorDecimal(payment.principalMinor)} • Interest ${minorDecimal(payment.interestMinor)}"
        split(ReportLine(
            id = "loan-payment:${payment.id}", date = LocalDate.ofEpochDay(payment.epochDay), scope = "Loans",
            type = ReportLineType.LOAN_PAYMENT, category = if (borrowed) "Loan interest" else "Interest received",
            accountOrPayer = "${state.accountName(payment.account)} • ${loan.counterparty}",
            amountMinor = payment.amountMinor, currencyCode = book.loanAccount(loan).currency,
            cashFlowCategory = when {
                payment.kind == LoanEntryKind.ADVANCE -> if (borrowed) "Loan proceeds" else "Principal lent"
                else -> if (borrowed) "Loan repayment" else "Loan repayment received"
            },
            note = parts + payment.note.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty(),
            lineItemDescription = parts
        ), postings(RecordKind.LOAN_PAYMENT, payment.id))
    }

    /** The fees of a loan, and the unpaid interest that became part of it. */
    private fun loanCosts(): List<ReportLine> = state.loans.flatMap { loan ->
        val borrowed = loan.direction == LoanDirection.BORROWED
        book.loan(loan).filter { it.epochDay in days && (it.record.kind == RecordKind.LOAN_FEE || it.record.kind == RecordKind.LOAN_INTEREST_ADDED) }.map { entry ->
            val fee = entry.record.kind == RecordKind.LOAN_FEE
            val account = ownAccounts(entry.postings).firstOrNull()?.let(state::accountName)
            val category = when {
                fee -> if (borrowed) "Loan fees" else "Loan fees received"
                else -> if (borrowed) "Loan interest" else "Interest received"
            }
            ReportLine(
                id = "loan-cost:${entry.record.id}", date = LocalDate.ofEpochDay(entry.epochDay), scope = "Loans",
                type = if (borrowed) ReportLineType.EXPENSE else ReportLineType.INCOME, category = category,
                accountOrPayer = listOfNotNull(account, loan.counterparty).joinToString(" • "),
                amountMinor = entry.postings.sumExact { it.amountMinor.coerceAtLeast(0L) }, currencyCode = book.loanAccount(loan).currency,
                cashFlowCategory = category, note = if (account == null) "Added to the loan; no money left an account." else "",
                accountIds = ownAccounts(entry.postings)
            ).with(impact(entry.postings))
        }
    }

    /** The user's own share of the group's entries, and the money the user moved for the group. An entry the user only paid for shows what was paid. */
    private fun ownPartOf(group: FriendGroup): List<ReportLine> = group.expenses.filter { it.epochDay in days }.flatMap { entry ->
        val postings = postings(RecordKind.GROUP_ENTRY, entry.id, group.id).ifEmpty { return@flatMap emptyList() }
        val share = postings.filter { it.account.key is AccountKey.Category }.sumExact { abs(it.amountMinor) }
        val line = sharedEntry(group, entry, if (share == 0L) entry.amountMinor else share)
        // The account is the payer's, so it is the user's only when the user paid.
        split(if (ownAccounts(postings).isEmpty()) line.copy(accountOrPayer = entry.paidBy) else line, postings)
    } + group.settlements.filter { it.epochDay in days }.flatMap { settlement ->
        val postings = postings(RecordKind.SETTLEMENT, settlement.id, group.id).ifEmpty { return@flatMap emptyList() }
        val received = group.currentName(settlement.to, settlement.toUserId) == state.ownerName
        split(settlement(group, settlement, if (received) "Settlement received" else "Settlement paid"), postings)
    }

    /** The full amounts of the group, whoever paid them. */
    private fun wholeGroup(group: FriendGroup): List<ReportLine> = group.expenses.filter { it.epochDay in days }.map { entry ->
        val income = if (entry.type == TransactionType.INCOME) entry.amountMinor else 0L
        val expense = if (entry.type == TransactionType.EXPENSE) entry.amountMinor else 0L
        val fromMoney = book.own(entry.account).liquid
        sharedEntry(group, entry, entry.amountMinor).copy(
            incomeImpactMinor = income, expenseImpactMinor = expense, spendingImpactMinor = expense,
            cashInImpactMinor = if (fromMoney) income else 0L, cashOutImpactMinor = if (fromMoney) expense else 0L
        )
    } + group.settlements.filter { it.epochDay in days }.map { settlement(group, it, "Internal settlement") }

    private fun sharedEntry(group: FriendGroup, entry: SharedExpense, amount: Long) = ReportLine(
        id = "group:${group.id}:${entry.id}", date = LocalDate.ofEpochDay(entry.epochDay), scope = group.name,
        type = if (entry.type == TransactionType.EXPENSE) ReportLineType.EXPENSE else ReportLineType.INCOME,
        category = entry.category, accountOrPayer = "${state.accountName(entry.account)} • ${entry.paidBy}", amountMinor = amount, currencyCode = book.home,
        cashFlowCategory = if (entry.type == TransactionType.EXPENSE) "Shared payment" else "Shared income received",
        note = entry.note, attachmentNames = entry.attachments.map { it.fileName }
    )

    private fun settlement(group: FriendGroup, item: Settlement, cashFlowCategory: String) = ReportLine(
        id = "settlement:${group.id}:${item.id}", date = LocalDate.ofEpochDay(item.epochDay), scope = group.name,
        type = ReportLineType.SETTLEMENT, category = "Settlement", accountOrPayer = "${item.from} → ${item.to}",
        amountMinor = item.amountMinor, currencyCode = book.home, cashFlowCategory = cashFlowCategory, note = ""
    )
}

fun reportCsv(lines: List<ReportLine>): String = buildString {
    appendLine("date,time,scope,type,category,cash_flow_category,account_or_payer,parent_transaction_id,line_item,cash_amount_minor,income_impact_minor,expense_impact_minor,spending_impact_minor,cash_in_impact_minor,cash_out_impact_minor,currency,payment_method,note,attachments")
    lines.forEach { line ->
        appendLine(
            listOf(
                line.date.toString(), line.minuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty(), line.scope, line.type.name, line.category, line.cashFlowCategory, line.accountOrPayer,
                line.parentTransactionId.orEmpty(), line.lineItemDescription,
                line.amountMinor.toString(), line.incomeImpactMinor.toString(), line.expenseImpactMinor.toString(), line.spendingImpactMinor.toString(),
                line.cashInImpactMinor.toString(), line.cashOutImpactMinor.toString(),
                line.currencyCode, line.paymentMethod, line.note, line.attachmentNames.joinToString("; ")
            ).joinToString(",") { csvCell(it) }
        )
    }
}

private fun minorDecimal(minor: Long): String = java.math.BigDecimal.valueOf(minor, 2).setScale(2).toPlainString()
private fun csvCell(value: String): String = "\"${value.replace("\"", "\"\"")}\""
