package com.venusta.app.ledger

import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName

enum class FinanceActivityKind {
    PERSONAL_EXPENSE, PERSONAL_INCOME, GROUP_EXPENSE, GROUP_INCOME, GROUP_SETTLEMENT, TRANSFER,
    LOAN_STARTED, LOAN_PAYMENT, INVESTMENT
}

data class FinanceActivity(
    val id: String,
    val epochDay: Long,
    val kind: FinanceActivityKind,
    val title: String,
    val subtitle: String,
    /** The change to the user's own account; for a shared entry the user's own share. */
    val signedAmountMinor: Long,
    val searchableText: String,
    val personalTransactionId: String? = null,
    val sharedGroupId: String? = null,
    val sharedEntryId: String? = null,
    val settlementId: String? = null,
    val transferId: String? = null,
    val loanId: String? = null,
    val loanPaymentId: String? = null,
    val investmentId: String? = null,
    val investmentEntryId: String? = null,
    /** For display only: the size of a record that did not change the total, such as a transfer between own accounts or a financed car. */
    val movedAmountMinor: Long = 0L,
    /** The currency of both amounts. */
    val currencyCode: String,
    /** The user's own accounts that the record changed, or will change when its amount is added. */
    val accountIds: Set<String>
)

/** Every saved record as one line for the activity list, newest first. */
fun financeActivity(book: PersonalBook): List<FinanceActivity> = buildList {
    val state = book.state
    fun postings(kind: RecordKind, id: String, groupId: String? = null): List<Posting> =
        book.journal.entryOf(RecordRef(kind, id, groupId))?.postings.orEmpty()
    fun List<Posting>.own(): Posting? = firstOrNull { it.account.key is AccountKey.Own }
    fun accountId(key: AccountKey): String? = when (key) {
        is AccountKey.Own -> key.accountId
        is AccountKey.AwaitingAmount -> key.accountId
        else -> null
    }
    fun List<Posting>.accountIds(): Set<String> = mapNotNull { accountId(it.account.key) }.toSet()

    state.transactions.forEach { item ->
        val income = item.type == TransactionType.INCOME
        val postings = postings(RecordKind.TRANSACTION, item.id)
        val setName = item.expenseSetId?.let { id -> state.expenseSets.firstOrNull { it.id == id }?.name }
        add(
            FinanceActivity(
                id = "personal:${item.id}",
                epochDay = item.epochDay,
                kind = if (income) FinanceActivityKind.PERSONAL_INCOME else FinanceActivityKind.PERSONAL_EXPENSE,
                title = item.note.ifBlank { item.category },
                subtitle = listOfNotNull(setName, item.category, state.accountName(item.account), item.lineItems.takeIf { it.isNotEmpty() }?.let { "${it.size} items" }).joinToString(" • "),
                signedAmountMinor = postings.own()?.amountMinor ?: 0L,
                currencyCode = book.own(item.account).currency,
                accountIds = postings.accountIds(),
                searchableText = "${item.note} ${item.category} ${state.accountName(item.account)} ${setName.orEmpty()} ${item.attachments.joinToString { it.fileName }} ${item.lineItems.joinToString { "${it.description} ${it.category}" }}",
                personalTransactionId = item.id
            )
        )
    }
    state.transfers.forEach { transfer ->
        add(
            FinanceActivity(
                id = "transfer:${transfer.id}",
                epochDay = transfer.epochDay,
                kind = FinanceActivityKind.TRANSFER,
                title = "${state.accountName(transfer.fromAccount)} → ${state.accountName(transfer.toAccount)}",
                subtitle = transfer.note.ifBlank { "Account transfer" },
                signedAmountMinor = 0L,
                movedAmountMinor = transfer.amountMinor,
                currencyCode = book.own(transfer.fromAccount).currency,
                // From the record: a transfer that waits for its amount has no postings yet.
                accountIds = listOf(transfer.fromAccount, transfer.toAccount).mapNotNull { accountId(book.own(it).key) }.toSet(),
                searchableText = "${state.accountName(transfer.fromAccount)} ${state.accountName(transfer.toAccount)} ${transfer.note} transfer withdrew deposited",
                transferId = transfer.id
            )
        )
    }
    state.loans.forEach { loan ->
        val borrowed = loan.direction == LoanDirection.BORROWED
        val postings = postings(RecordKind.LOAN, loan.id)
        add(
            FinanceActivity(
                id = "loan:${loan.id}", epochDay = loan.startEpochDay, kind = FinanceActivityKind.LOAN_STARTED,
                title = if (loan.purpose != LoanPurpose.CASH) "${loan.purpose.label} with ${loan.counterparty}" else if (borrowed) "Borrowed from ${loan.counterparty}" else "Lent to ${loan.counterparty}",
                subtitle = listOfNotNull(loan.planType.label, state.accountName(loan.account), loan.purpose.label.takeIf { loan.purpose != LoanPurpose.CASH }).joinToString(" • "),
                signedAmountMinor = postings.own()?.amountMinor ?: 0L,
                movedAmountMinor = loan.principalMinor,
                currencyCode = book.loanAccount(loan).currency,
                accountIds = postings.accountIds(),
                searchableText = "${loan.counterparty} ${loan.note} ${loan.planType.label} ${loan.purpose.label} loan borrowed lent ${state.accountName(loan.account)}",
                loanId = loan.id
            )
        )
    }
    state.loanPayments.forEach { payment ->
        val loan = state.loans.firstOrNull { it.id == payment.loanId } ?: return@forEach
        val borrowed = loan.direction == LoanDirection.BORROWED
        val postings = postings(RecordKind.LOAN_PAYMENT, payment.id)
        val money = postings.own()
        add(
            FinanceActivity(
                id = "loan-payment:${payment.id}", epochDay = payment.epochDay, kind = FinanceActivityKind.LOAN_PAYMENT,
                title = when {
                    payment.kind == LoanEntryKind.ADVANCE -> if (borrowed) "Borrowed from ${loan.counterparty}" else "Lent to ${loan.counterparty}"
                    else -> if (borrowed) "Repaid ${loan.counterparty}" else "Payment from ${loan.counterparty}"
                },
                subtitle = "${if (loan.planType == LoanPlanType.OPEN) "Running account" else "Principal + interest"} • ${state.accountName(payment.account)}${if (!payment.affectsCashBalance) " • historical, no cash effect" else ""}",
                signedAmountMinor = money?.amountMinor ?: 0L,
                currencyCode = money?.account?.currency ?: book.loanAccount(loan).currency,
                accountIds = postings.accountIds(),
                searchableText = "${loan.counterparty} ${payment.note} loan repayment principal interest ${state.accountName(payment.account)}",
                loanId = loan.id, loanPaymentId = payment.id
            )
        )
    }
    state.investmentEntries.forEach { entry ->
        val investment = state.investments.firstOrNull { it.id == entry.investmentId } ?: return@forEach
        val postings = postings(RecordKind.INVESTMENT_ENTRY, entry.id)
        val money = postings.own()
        add(
            FinanceActivity(
                id = "investment:${entry.id}", epochDay = entry.epochDay, kind = FinanceActivityKind.INVESTMENT,
                title = entry.type.label, subtitle = "${investment.name} • ${entry.category}",
                signedAmountMinor = money?.amountMinor ?: 0L,
                movedAmountMinor = entry.amountMinor,
                currencyCode = money?.account?.currency ?: book.home,
                accountIds = postings.accountIds(),
                searchableText = "${investment.name} ${entry.type.label} ${entry.category} ${entry.counterparty} ${entry.note}",
                investmentId = investment.id, investmentEntryId = entry.id
            )
        )
    }
    state.groups.forEach { group ->
        group.expenses.forEach { entry ->
            val postings = postings(RecordKind.GROUP_ENTRY, entry.id, group.id)
            val share = postings.filter { it.account.key is AccountKey.Category }.sumExact { it.amountMinor }
            add(
                FinanceActivity(
                    id = "group-entry:${group.id}:${entry.id}",
                    epochDay = entry.epochDay,
                    kind = if (entry.type == TransactionType.INCOME) FinanceActivityKind.GROUP_INCOME else FinanceActivityKind.GROUP_EXPENSE,
                    title = entry.title,
                    subtitle = "${group.name} • ${entry.paidBy} ${if (entry.type == TransactionType.INCOME) "received" else "paid"} • your share",
                    signedAmountMinor = -share,
                    currencyCode = book.home,
                    accountIds = postings.accountIds(),
                    searchableText = "${entry.title} ${entry.note} ${entry.category} ${entry.paidBy} ${group.name} ${entry.participants.joinToString()} ${entry.attachments.joinToString { it.fileName }}",
                    sharedGroupId = group.id,
                    sharedEntryId = entry.id
                )
            )
        }
        group.settlements.forEach { settlement ->
            val postings = postings(RecordKind.SETTLEMENT, settlement.id, group.id)
            val money = postings.own()
            add(
                FinanceActivity(
                    id = "group-settlement:${group.id}:${settlement.id}",
                    epochDay = settlement.epochDay,
                    kind = FinanceActivityKind.GROUP_SETTLEMENT,
                    title = "${settlement.from} paid ${settlement.to}",
                    subtitle = "${group.name} • settlement",
                    signedAmountMinor = money?.amountMinor ?: 0L,
                    currencyCode = money?.account?.currency ?: book.home,
                    accountIds = postings.accountIds(),
                    searchableText = "${settlement.from} ${settlement.to} ${group.name} settlement",
                    sharedGroupId = group.id,
                    settlementId = settlement.id
                )
            )
        }
    }
}.sortedWith(compareByDescending<FinanceActivity> { it.epochDay }.thenByDescending { it.id })
