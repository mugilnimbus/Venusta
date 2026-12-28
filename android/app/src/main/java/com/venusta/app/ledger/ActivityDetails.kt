package com.venusta.app.ledger

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import java.time.LocalDate
import kotlin.math.abs

/** One fact of an entry. [detail] is a second, smaller line under the label. */
data class DetailFact(val label: String, val value: String, val detail: String = "")

/** Facts that belong together. The first group of an entry has no title. */
data class DetailFacts(val title: String?, val facts: List<DetailFact>)

/** What the page of one entry shows. [attention] is set only when the user must still do something. */
data class ActivityDetails(
    val kind: String,
    val amountMinor: Long,
    val currencyCode: String,
    /** True when the amount is a change to the user's own money or share, so its sign matters. */
    val signed: Boolean,
    val groups: List<DetailFacts>,
    val attention: String? = null
)

/** The facts of one line of the activity list. What happened to the user's own accounts comes from the postings of the record. */
fun activityDetails(activity: FinanceActivity, book: PersonalBook, today: LocalDate = LocalDate.now()): ActivityDetails = when {
    activity.personalTransactionId != null -> transactionDetails(activity.personalTransactionId, book)
    activity.transferId != null -> transferDetails(activity.transferId, book)
    activity.loanPaymentId != null -> loanPaymentDetails(activity.loanPaymentId, book, today)
    activity.loanId != null -> loanDetails(activity.loanId, book, today)
    activity.investmentEntryId != null -> investmentDetails(activity.investmentEntryId, book, today)
    activity.settlementId != null -> settlementDetails(activity.sharedGroupId, activity.settlementId, book)
    else -> sharedEntryDetails(activity.sharedGroupId, requireNotNull(activity.sharedEntryId), book)
}

/** What one record did to one own account of the user. */
private class AccountEffect(private val book: PersonalBook, record: RecordRef, private val account: String?) {
    private val postings = book.journal.entryOf(record)?.postings.orEmpty()
    private val own = postings.firstOrNull { it.account.key is AccountKey.Own }
    private val waits = postings.any { it.account.key is AccountKey.AwaitingAmount }

    val attention: String?
        get() = "${name()} holds another currency and has not changed yet. Edit the entry to add the amount in that currency.".takeIf { waits }

    /** Shows the change of the account when it moved, otherwise the amount of the record. */
    fun details(kind: String, recordMinor: Long, currency: String, groups: List<DetailFacts>) = ActivityDetails(
        kind, own?.amountMinor ?: recordMinor, own?.account?.currency ?: currency, signed = own != null, groups, attention
    )

    fun accountFact(): DetailFact? = account?.let { DetailFact("Account", name(), if (own == null && !waits) "Balance not changed" else "") }

    /** The rate between the record and an account in another currency. */
    fun rateFact(recordMinor: Long, currency: String): DetailFact? = own?.let { rate(recordMinor, currency, abs(it.amountMinor), it.account.currency) }

    private fun name() = book.state.accountName(account ?: DEFAULT_BANK_ACCOUNT_ID)
}

private fun rate(amountMinor: Long, currency: String, otherMinor: Long, otherCurrency: String): DetailFact? =
    if (currency == otherCurrency) null
    else exchangeRate(amountMinor, otherMinor)?.let { DetailFact("Exchange rate", "1 $currency = ${it.toPlainString()} $otherCurrency", "${money(amountMinor, currency)} = ${money(otherMinor, otherCurrency)}") }

private fun optional(label: String, value: String): DetailFact? = DetailFact(label, value).takeIf { value.isNotBlank() }
private fun files(count: Int): DetailFact? = DetailFact("Files", count.toString()).takeIf { count > 0 }

private fun transactionDetails(id: String, book: PersonalBook): ActivityDetails {
    val item = book.state.transactions.first { it.id == id }
    val currency = book.own(item.account).currency
    val effect = AccountEffect(book, RecordRef(RecordKind.TRANSACTION, id), item.account)
    val facts = listOfNotNull(
        DetailFact("Category", item.category),
        effect.accountFact(),
        optional("Paid with", item.paymentMethod),
        item.minuteOfDay?.let { DetailFact("Time", "%02d:%02d".format(it / 60, it % 60)) },
        book.state.expenseSets.firstOrNull { it.id == item.expenseSetId }?.let { DetailFact("Expense set", it.name) },
        files(item.attachments.size)
    )
    val items = item.lineItems.map { DetailFact(it.description, money(it.amountMinor, currency), it.category) }
    return effect.details(
        if (item.type == TransactionType.INCOME) "Income" else "Expense", item.amountMinor, currency,
        listOfNotNull(DetailFacts(null, facts), DetailFacts("Items", items).takeIf { items.isNotEmpty() })
    )
}

private fun transferDetails(id: String, book: PersonalBook): ActivityDetails {
    val state = book.state
    val item = state.transfers.first { it.id == id }
    val from = book.own(item.fromAccount).currency
    val to = book.own(item.toAccount).currency
    val received = transferReceivedMinor(state, item)
    val exchanged = received?.takeIf { from != to }
    return ActivityDetails(
        "Transfer", item.amountMinor, from, signed = false,
        listOf(DetailFacts(null, listOfNotNull(
            DetailFact("From", state.accountName(item.fromAccount)),
            DetailFact("To", state.accountName(item.toAccount)),
            exchanged?.let { DetailFact("Received", money(it, to)) },
            exchanged?.let { rate(item.amountMinor, from, it, to) },
            optional("Note", item.note)
        ))),
        "No balance has changed yet. Edit the transfer to add the amount that arrived in ${state.accountName(item.toAccount)}.".takeIf { received == null }
    )
}

private fun loanDetails(id: String, book: PersonalBook, today: LocalDate): ActivityDetails {
    val state = book.state
    val loan = state.loans.first { it.id == id }
    val currency = book.loanAccount(loan).currency
    val change = loan.initialAccountChangeMinor
    val account = state.accountName(loan.account)
    val financed = loan.purpose != LoanPurpose.CASH
    val facts = listOfNotNull(
        when {
            change == loan.principalMinor -> DetailFact("Added to", account)
            change == -loan.principalMinor && !financed -> DetailFact("Taken from", account)
            change > 0 -> DetailFact("Added to $account", money(change, currency))
            change < 0 && financed -> DetailFact("Down payment from $account", money(-change, currency))
            change < 0 -> DetailFact("Taken from $account", money(-change, currency))
            else -> DetailFact("Account", account, "Balance not changed")
        },
        DetailFact("Down payment", money(loan.downPaymentMinor, currency), "Balance not changed").takeIf { financed && change == 0L && loan.downPaymentMinor > 0 },
        DetailFact("Used for", loan.purpose.label).takeIf { financed },
        DetailFact("Repayment", loan.planType.label).takeIf { loan.planType != LoanPlanType.OPEN },
        DetailFact("Interest rate", "${minorInput(loan.annualInterestBps)} % a year").takeIf { loan.annualInterestBps > 0 },
        DetailFact("Fees", money(loan.fees.sumExact { it.amountMinor }, currency)).takeIf { loan.fees.isNotEmpty() },
        loan.reconciledBalanceMinor?.let { DetailFact("Balance from lender", money(it, currency)) },
        optional("Note", loan.note)
    )
    return ActivityDetails(
        if (loan.direction == LoanDirection.BORROWED) "Loan you took" else "Loan you gave", loan.principalMinor, currency, signed = false,
        listOf(DetailFacts(null, facts), owedToday(loan.id, book, today))
    )
}

/** What is owed on the loan today: the principal and the interest apart, when there is interest. */
private fun owedToday(loanId: String, book: PersonalBook, today: LocalDate): DetailFacts {
    val loan = book.state.loans.first { it.id == loanId }
    val currency = book.loanAccount(loan).currency
    val standing = loanStanding(loan, book.state, today)
    val interest = loanAccruedInterest(loan, book.state, today)
    val owed = DetailFact(if (standing.direction == LoanDirection.BORROWED) "You owe" else "Owed to you", money(standing.owedMinor, currency))
    return DetailFacts("Today", if (interest == 0L) listOf(owed) else listOf(
        DetailFact("Loan left", money(standing.owedMinor - interest, currency)), DetailFact("Unpaid interest", money(interest, currency)), owed
    ))
}

private fun loanPaymentDetails(id: String, book: PersonalBook, today: LocalDate): ActivityDetails {
    val payment = book.state.loanPayments.first { it.id == id }
    val loan = book.state.loans.first { it.id == payment.loanId }
    val currency = book.loanAccount(loan).currency
    val effect = AccountEffect(book, RecordRef(RecordKind.LOAN_PAYMENT, id), payment.account)
    val running = loan.planType == LoanPlanType.OPEN
    val facts = listOfNotNull(
        effect.accountFact(),
        DetailFact("Loan", money(payment.principalMinor, currency)).takeIf { !running },
        DetailFact("Interest", money(payment.interestMinor, currency)).takeIf { !running },
        effect.rateFact(payment.amountMinor, currency),
        optional("Note", payment.note)
    )
    val kind = when {
        payment.kind == LoanEntryKind.REPAYMENT -> "Loan payment"
        loan.direction == LoanDirection.BORROWED -> "Borrowed money"
        else -> "Money lent"
    }
    return effect.details(kind, payment.amountMinor, currency, listOf(DetailFacts(null, facts), owedToday(loan.id, book, today)))
}

private fun investmentDetails(id: String, book: PersonalBook, today: LocalDate): ActivityDetails {
    val entry = book.state.investmentEntries.first { it.id == id }
    val investment = book.state.investments.first { it.id == entry.investmentId }
    val effect = AccountEffect(book, RecordRef(RecordKind.INVESTMENT_ENTRY, id), entry.personalAccountId)
    val value = investmentSummary(book, investment, today)
    val facts = listOfNotNull(
        DetailFact("Investment", investment.name),
        DetailFact("Category", entry.category).takeIf { entry.category != entry.type.label },
        effect.accountFact(),
        DetailFact("Cost of what was sold", money(entry.basisMinor, book.home)).takeIf { entry.basisMinor > 0 },
        effect.rateFact(entry.amountMinor, book.home),
        optional("With", entry.counterparty),
        optional("Note", entry.note),
        files(entry.attachments.size)
    )
    return effect.details("Investment", entry.amountMinor, book.home, listOf(DetailFacts(null, facts), DetailFacts("Today", listOf(
        DetailFact("Value", money(value.currentValueMinor, book.home)),
        DetailFact("Cost", money(value.costBasisMinor, book.home)),
        DetailFact(if (value.unrealizedGainMinor < 0) "Loss" else "Gain", money(abs(value.unrealizedGainMinor), book.home))
    ))))
}

private fun sharedEntryDetails(groupId: String?, id: String, book: PersonalBook): ActivityDetails {
    val group = book.state.groups.first { it.id == groupId }
    val entry = group.expenses.first { it.id == id }
    val income = entry.type == TransactionType.INCOME
    val payer = group.payer(entry)
    val handled = payer == book.state.ownerName
    val record = RecordRef(RecordKind.GROUP_ENTRY, id, group.id)
    val effect = AccountEffect(book, record, entry.account.takeIf { handled })
    val postings = book.journal.entryOf(record)?.postings.orEmpty()
    val share = -postings.filter { it.account.key is AccountKey.Category }.sumExact { it.amountMinor }
    val others = postings.filter { it.account.key is AccountKey.Member }.sumExact { it.amountMinor }
    val facts = listOfNotNull(
        DetailFact("Group", group.name),
        DetailFact("Full amount", money(entry.amountMinor, book.home)),
        DetailFact(if (income) "Received by" else "Paid by", if (handled) "You" else payer),
        effect.accountFact(),
        DetailFact("Shared by", entry.participants.sorted().joinToString()),
        DetailFact("Share of the others", money(abs(others), book.home)).takeIf { handled && others != 0L },
        DetailFact("Category", entry.category),
        effect.rateFact(entry.amountMinor, book.home),
        optional("Note", entry.note),
        files(entry.attachments.size)
    )
    return ActivityDetails(if (income) "Your share of an income" else "Your share of an expense", share, book.home, signed = true, listOf(DetailFacts(null, facts)), effect.attention)
}

private fun settlementDetails(groupId: String?, id: String, book: PersonalBook): ActivityDetails {
    val group = book.state.groups.first { it.id == groupId }
    val item = group.settlements.first { it.id == id }
    val from = group.currentName(item.from, item.fromUserId)
    val to = group.currentName(item.to, item.toUserId)
    val involved = book.state.ownerName in setOf(from, to)
    val account = (item.account?.takeIf { id -> book.state.financialAccounts.any { it.id == id } } ?: DEFAULT_BANK_ACCOUNT_ID).takeIf { involved }
    val effect = AccountEffect(book, RecordRef(RecordKind.SETTLEMENT, id, group.id), account)
    return effect.details("Group settlement", item.amountMinor, book.home, listOf(DetailFacts(null, listOfNotNull(
        DetailFact("Group", group.name), DetailFact("From", from), DetailFact("To", to),
        effect.accountFact(), effect.rateFact(item.amountMinor, book.home)
    ))))
}
