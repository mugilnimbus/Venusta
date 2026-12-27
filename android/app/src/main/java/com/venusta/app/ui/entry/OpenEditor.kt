package com.venusta.app.ui.entry

import com.venusta.app.assistant.AssistantChangeAction
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.assistant.AssistantRecordChange
import com.venusta.app.assistant.LedgerCommand
import com.venusta.app.assistant.SavedRecordKind
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.Budget
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.ledger.loanOutstandingPrincipal

/** What an editor shows. */
sealed interface EditorContent {
    data class Entry(val item: Transaction? = null, val expenseSetId: String? = null) : EditorContent
    data class Transfer(val item: AccountTransfer? = null) : EditorContent
    data class LoanPlan(val item: Loan? = null) : EditorContent
    data class Payment(val loan: Loan, val item: LoanPayment? = null) : EditorContent
    data class Schedule(val item: ScheduledPayment? = null) : EditorContent
    data class Shared(val group: FriendGroup, val item: SharedExpense? = null) : EditorContent
    data class GroupSettlement(val group: FriendGroup, val item: Settlement) : EditorContent
    /** [isNewInvestment] is true when the investment itself is created with its first entry. */
    data class InvestmentRecord(val investment: Investment, val item: InvestmentEntry, val isNewInvestment: Boolean = false) : EditorContent
    data class CategoryBudget(val item: Budget, val originalCategory: String?) : EditorContent
}

/**
 * The editor that is open over the current screen. [recordId] is the record that Save replaces, or null for a new one.
 * [cardId] names the assistant card that the editor corrects, so the card closes once the record is saved.
 */
data class OpenEditor(val content: EditorContent, val recordId: String? = null, val cardId: String? = null)

/** The normal editor for an assistant card, filled with what the assistant prepared. Null when nothing can be edited any more. */
internal fun editorForCard(draft: AssistantEntryDraft, state: FinanceState): OpenEditor? {
    draft.change?.let { return editorForChange(draft.id, it, state) }
    val day = draft.date.toEpochDay()
    val content: EditorContent? = when (draft.kind) {
        AssistantEntryKind.EXPENSE, AssistantEntryKind.INCOME -> EditorContent.Entry(Transaction(
            draft.id, draft.amountMinor, draft.type, draft.suggestedNewCategory ?: draft.category, draft.accountId.ifBlank { DEFAULT_BANK_ACCOUNT_ID },
            day, note = draft.note, paymentMethod = draft.paymentMethod
        ))
        AssistantEntryKind.TRANSFER -> EditorContent.Transfer(AccountTransfer(draft.id, draft.amountMinor, draft.accountId, draft.toAccountId, day, draft.note, draft.receivedMinor))
        AssistantEntryKind.LOAN -> draft.loan?.let { loan ->
            EditorContent.LoanPlan(Loan(
                id = draft.id, counterparty = loan.counterparty, direction = loan.direction, principalMinor = draft.amountMinor,
                account = draft.accountId, startEpochDay = day, dueDay = loan.dueDate.dayOfMonth, note = draft.note, firstDueEpochDay = loan.dueDate.toEpochDay()
            ))
        }
        AssistantEntryKind.LOAN_PAYMENT -> state.loans.firstOrNull { it.id == draft.loanPayment?.loanId }?.let { loan ->
            val principal = minOf(draft.amountMinor, loanOutstandingPrincipal(loan, state))
            EditorContent.Payment(loan, LoanPayment(draft.id, loan.id, draft.amountMinor, principal, draft.amountMinor - principal, draft.accountId, day, draft.note))
        }
        AssistantEntryKind.INVESTMENT -> draft.investment?.let { terms ->
            val known = state.investments.firstOrNull { it.id == terms.investmentId }
            val investment = known ?: Investment(draft.id, terms.name, InvestmentKind.PASSIVE, startEpochDay = day)
            val contribution = InvestmentEntryType.CONTRIBUTION
            EditorContent.InvestmentRecord(
                investment, InvestmentEntry(draft.id, investment.id, contribution, draft.amountMinor, contribution.label, personalAccountId = draft.accountId, epochDay = day, note = draft.note),
                isNewInvestment = known == null
            )
        }
        AssistantEntryKind.CHANGE, AssistantEntryKind.SETTING -> null
    }
    return content?.let { OpenEditor(it, cardId = draft.id) }
}

private fun editorForChange(cardId: String, change: AssistantRecordChange, state: FinanceState): OpenEditor? {
    val (content, id) = when (val command = change.command) {
        is LedgerCommand.SaveTransaction -> EditorContent.Entry(command.item) to command.item.id
        is LedgerCommand.SaveTransfer -> EditorContent.Transfer(command.item) to command.item.id
        is LedgerCommand.SaveSchedule -> EditorContent.Schedule(command.item) to command.item.id
        is LedgerCommand.SaveLoanDetails -> EditorContent.LoanPlan(command.item) to command.item.id
        is LedgerCommand.SaveLoanPayment -> state.loans.firstOrNull { it.id == command.item.loanId }?.let { EditorContent.Payment(it, command.item) } to command.item.id
        is LedgerCommand.SaveInvestmentEntry -> state.investments.firstOrNull { it.id == command.item.investmentId }?.let { EditorContent.InvestmentRecord(it, command.item) } to command.item.id
        is LedgerCommand.SaveSharedEntry -> state.groups.firstOrNull { it.id == command.groupId }?.let { EditorContent.Shared(it, command.item) } to command.item.id
        is LedgerCommand.SaveSettlement -> state.groups.firstOrNull { it.id == command.groupId }?.let { EditorContent.GroupSettlement(it, command.item) } to command.item.id
        is LedgerCommand.SaveBudget -> EditorContent.CategoryBudget(command.item, command.originalCategory) to null
        is LedgerCommand.Delete -> null to null
    }
    return content?.let { OpenEditor(it, id.takeIf { change.action == AssistantChangeAction.EDIT }, cardId) }
}

/** The editor for a record that the assistant saved. */
internal fun editorForSaved(record: SavedRecordRef, state: FinanceState): OpenEditor? {
    val content = when (record.kind) {
        SavedRecordKind.TRANSACTION -> state.transactions.firstOrNull { it.id == record.id }?.let { EditorContent.Entry(it) }
        SavedRecordKind.TRANSFER -> state.transfers.firstOrNull { it.id == record.id }?.let { EditorContent.Transfer(it) }
        SavedRecordKind.LOAN -> state.loans.firstOrNull { it.id == record.id }?.let { EditorContent.LoanPlan(it) }
        SavedRecordKind.LOAN_PAYMENT -> state.loanPayments.firstOrNull { it.id == record.id }?.let { payment ->
            state.loans.firstOrNull { it.id == payment.loanId }?.let { EditorContent.Payment(it, payment) }
        }
        SavedRecordKind.INVESTMENT_ENTRY -> state.investmentEntries.firstOrNull { it.id == record.id }?.let { investmentEditor(it, state) }
    }
    return content?.let { OpenEditor(it, record.id) }
}

internal fun investmentEditor(entry: InvestmentEntry, state: FinanceState): EditorContent? =
    state.investments.firstOrNull { it.id == entry.investmentId }?.let { EditorContent.InvestmentRecord(it, entry) }
