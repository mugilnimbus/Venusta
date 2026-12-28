package com.venusta.app.assistant

import android.net.Uri
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.ledger.runningEntryKind
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.homeCurrency
import com.venusta.app.ledger.money
import com.venusta.app.ledger.nextLoanDue
import com.venusta.app.ledger.referenceCurrency
import java.time.LocalDate
import java.util.UUID

/** Where an assistant entry came from. */
enum class AssistantEntrySource { CHAT, PHOTO }

/** What a prepared entry will become in the ledger. */
enum class AssistantEntryKind { EXPENSE, INCOME, TRANSFER, LOAN, LOAN_PAYMENT, INVESTMENT, CHANGE, SETTING }

/** A payment on an existing loan: paying back money borrowed, or receiving back money lent. */
data class AssistantLoanPaymentTerms(val loanId: String, val counterparty: String, val direction: LoanDirection) {
    fun entryKind(loan: Loan): LoanEntryKind =
        if (loan.planType == LoanPlanType.OPEN) runningEntryKind(loan, moneyOut = direction == LoanDirection.BORROWED) else LoanEntryKind.REPAYMENT
}

/** Money put into an investment. A null [investmentId] creates a new investment named [name]. */
data class AssistantInvestmentTerms(val investmentId: String?, val name: String)

/** Loan details on a draft. Borrowed or lent money is debt, never income or spending. */
data class AssistantLoanTerms(
    val direction: LoanDirection,
    val counterparty: String,
    /** The single repayment date. Without one, the money goes on the running account with that person. */
    val dueDate: LocalDate?
) {
    /** The loan that the card saves. */
    fun toLoan(draft: AssistantEntryDraft) = Loan(
        id = draft.id, counterparty = counterparty, direction = direction, principalMinor = draft.amountMinor, account = draft.accountId,
        startEpochDay = draft.date.toEpochDay(), planType = if (dueDate == null) LoanPlanType.OPEN else LoanPlanType.ONE_TIME,
        dueDay = dueDate?.dayOfMonth ?: 1, note = draft.note, firstDueEpochDay = dueDate?.toEpochDay()
    )
}

/**
 * A ledger entry the assistant prepared. Nothing is saved until the user taps Save on the card.
 * Finance builds every value here; the model only names them, and Finance checks each one.
 */
data class AssistantEntryDraft(
    val id: String = UUID.randomUUID().toString(),
    val source: AssistantEntrySource,
    val type: TransactionType,
    val amountMinor: Long,
    val category: String,
    val accountId: String,
    val accountName: String,
    val date: LocalDate,
    val note: String,
    val paymentMethod: String = "",
    val minuteOfDay: Int? = null,
    val lines: List<InvoiceLineCandidate> = emptyList(),
    val imageUri: Uri? = null,
    val warnings: List<String> = emptyList(),
    /** Two independent reads (vision model and OCR) found the same total. */
    val totalCrossChecked: Boolean = false,
    val analysis: InvoiceAnalysis? = null,
    /** Set for a loan card; then type only says which way the cash moves. */
    val loan: AssistantLoanTerms? = null,
    /** Set for a transfer: the money goes from [accountId] to this account. */
    val toAccountId: String = "",
    val toAccountName: String = "",
    /** What arrives in that account, when it holds another currency than [accountId]. */
    val receivedMinor: Long? = null,
    val loanPayment: AssistantLoanPaymentTerms? = null,
    val investment: AssistantInvestmentTerms? = null,
    /** An edit, a delete or another record kind, shown as a before → after card. */
    val change: AssistantRecordChange? = null,
    /** A basic app setting; it is applied at once, with Undo, and never shown as a card. */
    val setting: AssistantSettingChange? = null,
    /** A category that does not exist yet, named by the model. The user accepts it or chooses another before saving. */
    val suggestedNewCategory: String? = null
) {
    val pendingCategory: String? get() = suggestedNewCategory ?: InvoiceCategories.pendingCategory(lines)

    /** The card with the user's answer to [pendingCategory]. */
    fun withCategory(proposal: String, chosen: String): AssistantEntryDraft {
        if (lines.isEmpty()) return copy(category = chosen, suggestedNewCategory = null)
        val decided = InvoiceCategories.decideCategory(lines, proposal, chosen)
        return copy(
            lines = decided, analysis = analysis?.copy(lines = decided),
            category = decided.map { it.category }.distinctBy { it.lowercase() }.singleOrNull() ?: "Mixed"
        )
    }

    val kind: AssistantEntryKind get() = when {
        change != null -> AssistantEntryKind.CHANGE
        setting != null -> AssistantEntryKind.SETTING
        loan != null -> AssistantEntryKind.LOAN
        loanPayment != null -> AssistantEntryKind.LOAN_PAYMENT
        investment != null -> AssistantEntryKind.INVESTMENT
        toAccountId.isNotBlank() -> AssistantEntryKind.TRANSFER
        type == TransactionType.INCOME -> AssistantEntryKind.INCOME
        else -> AssistantEntryKind.EXPENSE
    }

    /**
     * One tap saves only a clean entry; anything Finance is unsure about needs the full review screen.
     * A photo also needs two independent reads (vision model and OCR) that found the same total.
     */
    val canSaveDirectly: Boolean get() = if (change != null || setting != null) warnings.isEmpty() else warnings.isEmpty() && pendingCategory == null && amountMinor > 0 && accountId.isNotBlank() && accountId != toAccountId &&
        (lines.isEmpty() || lines.sumOf { it.amountMinor } == amountMinor) &&
        (source != AssistantEntrySource.PHOTO || totalCrossChecked)
}

/** The currency of the amount: the account's own, and the home currency for an investment (docs/MONEY_MODEL.md section 10). */
fun AssistantEntryDraft.currency(accounts: List<FinancialAccount>, home: String): String =
    if (kind == AssistantEntryKind.INVESTMENT) home else accounts.currencyOf(accountId, home)

/** One line on what a prepared or saved entry does, such as "a transfer of EUR 200.00 from Bank to Savings". */
internal fun entryDescription(draft: AssistantEntryDraft, state: FinanceState): String {
    val amount = money(draft.amountMinor, draft.currency(state.financialAccounts, state.currencyCode))
    return when (draft.kind) {
        AssistantEntryKind.LOAN -> draft.loan!!.let { loan ->
            if (loan.direction == LoanDirection.BORROWED) "a loan: you borrowed $amount from ${loan.counterparty} into ${draft.accountName} on ${draft.date}${loan.dueDate?.let { ", due $it" }.orEmpty()}"
            else "a loan: you lent $amount to ${loan.counterparty} from ${draft.accountName} on ${draft.date}${loan.dueDate?.let { ", due $it" }.orEmpty()}"
        }
        AssistantEntryKind.LOAN_PAYMENT -> draft.loanPayment!!.let { payment ->
            if (payment.direction == LoanDirection.BORROWED) "a loan payment: you paid $amount back to ${payment.counterparty} from ${draft.accountName}"
            else "a loan payment: ${payment.counterparty} paid you $amount back into ${draft.accountName}"
        }
        AssistantEntryKind.INVESTMENT -> draft.investment!!.let { investment ->
            (if (investment.investmentId == null) "a new investment, ${investment.name}, with " else "money into ${investment.name}: ") + "$amount from ${draft.accountName}"
        }
        AssistantEntryKind.TRANSFER -> "a transfer of $amount from ${draft.accountName} to ${draft.toAccountName}" +
            draft.receivedMinor?.let { ", where ${money(it, referenceCurrency(state, draft.toAccountId))} arrived" }.orEmpty()
        AssistantEntryKind.INCOME -> "income of $amount · ${draft.suggestedNewCategory?.let { "$it (new)" } ?: draft.category} · ${draft.accountName}"
        AssistantEntryKind.EXPENSE -> "an expense of $amount · ${draft.suggestedNewCategory?.let { "$it (new)" } ?: draft.category} · ${draft.accountName}"
        AssistantEntryKind.CHANGE -> draft.change!!.let { "${it.title.lowercase()}: ${it.subject}" }
        AssistantEntryKind.SETTING -> draft.setting!!.let { "${it.label}: ${it.after}" }
    } + if (draft.kind in setOf(AssistantEntryKind.LOAN, AssistantEntryKind.CHANGE, AssistantEntryKind.SETTING)) "" else " · ${draft.date}"
}

/** A deterministic reply for prepared entries, so the chat never claims they were saved. */
internal fun entriesReadyMessage(drafts: List<AssistantEntryDraft>, state: FinanceState): String = when {
    drafts.size == 1 -> entryReadyMessage(drafts.single(), state)
    drafts.any { it.change != null } -> "${drafts.size} changes are ready: " + drafts.joinToString("; ") { entryDescription(it, state) } +
        ". Check each card and tap to confirm; nothing has changed yet."
    else -> "Ready to add ${drafts.size} entries: " + drafts.joinToString("; ") { entryDescription(it, state) } +
        ". Check each card and tap Save; nothing is saved yet."
}

/** A deterministic reply for a prepared entry, so the chat never claims it was saved. */
internal fun entryReadyMessage(draft: AssistantEntryDraft, state: FinanceState): String = if (draft.change != null) {
    val change = draft.change
    when (change.action) {
        AssistantChangeAction.DELETE -> "Ready to delete ${change.what.lowercase()}: ${change.subject}. Tap Delete on the card to confirm; nothing is deleted yet."
        AssistantChangeAction.EDIT -> "Ready to change ${change.subject}. Check the card and tap Save; nothing has changed yet."
        AssistantChangeAction.ADD -> "Ready to add ${change.what.lowercase()}: ${change.subject}. Check the card and tap Save; nothing is saved yet."
    }
} else buildString {
    append("Ready to add ").append(entryDescription(draft, state))
    if (draft.source == AssistantEntrySource.PHOTO) append(" from ").append(draft.note.lineSequence().first())
    append(". Check the card and tap Save; nothing is saved yet.")
}

/** What a saved entry contains, in one line, so the chat shows exactly what went into the ledger. */
internal fun savedSummary(draft: AssistantEntryDraft, state: FinanceState): String =
    "Saved " + entryDescription(draft, state) + ". Tap Edit to change it."

/** What a saved-entry card shows, read from the ledger as it is now, so an edit shows up on the card. */
data class SavedEntryView(val title: String, val amountMinor: Long, val currencyCode: String, val income: Boolean, val rows: List<Pair<String, String>>)

/** The card for a saved record, or null when the record is no longer in the ledger. */
fun savedEntryView(ref: SavedRecordRef, state: FinanceState): SavedEntryView? {
    fun day(epochDay: Long) = LocalDate.ofEpochDay(epochDay).toString()
    return when (ref.kind) {
        SavedRecordKind.TRANSACTION -> state.transactions.firstOrNull { it.id == ref.id }?.let { t ->
            val income = t.type == TransactionType.INCOME
            SavedEntryView(if (income) "Income" else "Expense", t.amountMinor, referenceCurrency(state, t.account), income, listOfNotNull(
                t.note.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }?.let { "Note" to it },
                "Category" to t.category, "Account" to state.accountName(t.account), "Date" to day(t.epochDay)
            ))
        }
        SavedRecordKind.LOAN -> state.loans.firstOrNull { it.id == ref.id }?.let { loan ->
            val borrowed = loan.direction == LoanDirection.BORROWED
            SavedEntryView(if (borrowed) "Loan · you borrowed" else "Loan · you lent", loan.principalMinor, referenceCurrency(state, loan.account), false, listOfNotNull(
                (if (borrowed) "From" else "To") to loan.counterparty, "Account" to state.accountName(loan.account),
                "Date" to day(loan.startEpochDay), nextLoanDue(loan, state)?.let { "Next due" to it.toString() }
            ))
        }
        SavedRecordKind.TRANSFER -> state.transfers.firstOrNull { it.id == ref.id }?.let { transfer ->
            SavedEntryView("Transfer", transfer.amountMinor, referenceCurrency(state, transfer.fromAccount), false, listOfNotNull(
                "From" to state.accountName(transfer.fromAccount), "To" to state.accountName(transfer.toAccount),
                transfer.receivedMinor?.let { "Received" to money(it, referenceCurrency(state, transfer.toAccount)) }, "Date" to day(transfer.epochDay)
            ))
        }
        SavedRecordKind.LOAN_PAYMENT -> state.loanPayments.firstOrNull { it.id == ref.id }?.let { payment ->
            val loan = state.loans.firstOrNull { it.id == payment.loanId }
            val lent = loan?.direction == LoanDirection.LENT
            val title = when (payment.kind) {
                LoanEntryKind.ADVANCE -> if (lent) "Loan · you lent" else "Loan · you borrowed"
                LoanEntryKind.REPAYMENT -> if (lent) "Loan payment · paid back to you" else "Loan payment"
            }
            SavedEntryView(title, payment.amountMinor, referenceCurrency(state, loan?.account ?: payment.account), false, listOfNotNull(
                loan?.let { "Loan with" to it.counterparty }, "Account" to state.accountName(payment.account), "Date" to day(payment.epochDay)
            ))
        }
        SavedRecordKind.INVESTMENT_ENTRY -> state.investmentEntries.firstOrNull { it.id == ref.id }?.let { entry ->
            SavedEntryView(entry.type.label, entry.amountMinor, homeCurrency(state), false, listOfNotNull(
                state.investments.firstOrNull { it.id == entry.investmentId }?.let { "Investment" to it.name },
                entry.personalAccountId?.let { "Account" to state.accountName(it) }, "Date" to day(entry.epochDay)
            ))
        }
    }
}

/**
 * The card in two short lines: a headline (the note, person or investment) and the rest joined,
 * such as "Transport · Cash · 5 Dec". A transfer reads "Bank → Cash".
 */
fun SavedEntryView.compactLines(): Pair<String, String> {
    val values = rows.toMap()
    val headline = values["Note"] ?: values["Loan with"] ?: values["Investment"]
        ?: values["From"]?.takeIf { "To" !in values } ?: values["To"]?.takeIf { "From" !in values } ?: title
    val date = values["Date"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let {
        it.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.getDefault()))
    }
    val details = buildList {
        if (headline != title) add(title)
        if ("From" in values && "To" in values) add("${values["From"]} → ${values["To"]}")
        values["Category"]?.let(::add)
        values["Account"]?.let(::add)
        values["Next due"]?.let { add("due $it") }
        date?.let(::add)
    }
    return headline to details.joinToString(" · ")
}
