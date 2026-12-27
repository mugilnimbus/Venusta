package com.venusta.app.edits

import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.assistant.AssistantEntrySource
import com.venusta.app.assistant.AssistantInvestmentTerms
import com.venusta.app.assistant.AssistantLoanPaymentTerms
import com.venusta.app.assistant.AssistantLoanTerms
import com.venusta.app.assistant.AssistantSettings
import com.venusta.app.assistant.AssistantUndo
import com.venusta.app.assistant.LedgerCommand
import com.venusta.app.assistant.SavedRecordKind
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.data.AppBaseTheme
import com.venusta.app.data.AppColorTheme
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.HomePanelPreferences
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.accountName
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ledger.homeCurrency
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.referenceCurrency
import java.time.LocalDate
import java.util.UUID

/** What happened to a card: whether it is in the ledger, the reason when it is not, and the record it became. */
data class CardOutcome(val saved: Boolean, val detail: String = "", val record: SavedRecordRef? = null)

/** Saves what the assistant prepared, through the same checks as an entry the user types. */
class AssistantCardEdits(private val ledger: LedgerWriter, private val edits: LedgerEdits) {
    /** Saves one card after the user's tap. A photo entry keeps its image as [attachment]. */
    fun save(draft: AssistantEntryDraft, attachment: EntryAttachment? = null): CardOutcome {
        draft.change?.let { return applyChange(it.command) }
        if (!draft.canSaveDirectly) return CardOutcome(false, "Open Review to check the highlighted details.")
        if (!isActive(draft.accountId)) return CardOutcome(false, "The account ${draft.accountName} is no longer active.")
        return when {
            draft.loan != null -> saveLoan(draft, draft.loan)
            draft.kind == AssistantEntryKind.TRANSFER -> saveTransfer(draft)
            draft.loanPayment != null -> saveLoanPayment(draft, draft.loanPayment)
            draft.investment != null -> saveInvestment(draft, draft.investment)
            else -> saveEntry(draft, attachment)
        }
    }

    private fun isActive(accountId: String) = ledger.state.financialAccounts.any { it.id == accountId && it.active }

    /** One repayment and no interest; the user can change the plan later under Loans. */
    private fun saveLoan(draft: AssistantEntryDraft, loan: AssistantLoanTerms): CardOutcome {
        val known = ledger.state.loans.map { it.id }.toSet()
        edits.loans.saveLoan(
            counterparty = loan.counterparty, direction = loan.direction, principalMinor = draft.amountMinor,
            account = draft.accountId, startDate = draft.date, planType = LoanPlanType.ONE_TIME, annualInterestBps = 0,
            termMonths = 1, dueDay = loan.dueDate.dayOfMonth, monthlyPaymentMinor = 0, note = draft.note,
            firstDueDate = loan.dueDate, reminderDaysBefore = 1, customRepayments = emptyList()
        )
        return outcome(SavedRecordKind.LOAN, ledger.state.loans.firstOrNull { it.id !in known }?.id)
    }

    private fun saveTransfer(draft: AssistantEntryDraft): CardOutcome {
        if (!isActive(draft.toAccountId)) return CardOutcome(false, "The account ${draft.toAccountName} is no longer active.")
        if (needsAmount(draft.toAccountId, referenceCurrency(ledger.state, draft.accountId), draft.receivedMinor)) return amountMissing
        val id = UUID.randomUUID().toString()
        edits.entries.saveTransfer(id, draft.amountMinor, draft.accountId, draft.toAccountId, draft.date, draft.note, draft.receivedMinor)
        return outcome(SavedRecordKind.TRANSFER, id.takeIf { ledger.state.transfers.any { it.id == id } })
    }

    /** Principal first; anything above the outstanding principal is interest. */
    private fun saveLoanPayment(draft: AssistantEntryDraft, terms: AssistantLoanPaymentTerms): CardOutcome {
        val loan = ledger.state.loans.firstOrNull { it.id == terms.loanId } ?: return CardOutcome(false, "The loan with ${terms.counterparty} no longer exists.")
        if (needsAmount(draft.accountId, referenceCurrency(ledger.state, loan.account))) return amountMissing
        val principal = minOf(draft.amountMinor, loanOutstandingPrincipal(loan, ledger.state))
        val id = UUID.randomUUID().toString()
        edits.loans.saveLoanPayment(loan.id, id, draft.amountMinor, principal, draft.amountMinor - principal, draft.accountId, draft.date, draft.note)
        return outcome(SavedRecordKind.LOAN_PAYMENT, id.takeIf { ledger.state.loanPayments.any { it.id == id } }, "Check the amount and date against the loan in Review.")
    }

    private fun saveInvestment(draft: AssistantEntryDraft, terms: AssistantInvestmentTerms): CardOutcome {
        if (needsAmount(draft.accountId, homeCurrency(ledger.state))) return amountMissing
        val investmentId = terms.investmentId ?: UUID.randomUUID().toString().also { edits.investments.saveInvestment(it, terms.name, InvestmentKind.PASSIVE, 10_000, draft.date, "") }
        if (ledger.state.investments.none { it.id == investmentId }) return CardOutcome(false, "The investment ${terms.name} could not be saved.")
        val id = UUID.randomUUID().toString()
        edits.investments.saveInvestmentEntry(id, investmentId, InvestmentEntryType.CONTRIBUTION, draft.amountMinor, InvestmentEntryType.CONTRIBUTION.label,
            draft.accountId, null, null, 0, 0, "", draft.date, draft.note)
        return outcome(SavedRecordKind.INVESTMENT_ENTRY, id.takeIf { ledger.state.investmentEntries.any { it.id == id } })
    }

    private fun saveEntry(draft: AssistantEntryDraft, attachment: EntryAttachment?): CardOutcome {
        val known = ledger.state.transactions.map { it.id }.toSet()
        when (draft.source) {
            AssistantEntrySource.CHAT -> edits.entries.saveTransaction(
                amountMinor = draft.amountMinor, type = draft.type, category = draft.category, account = draft.accountId,
                date = draft.date, note = draft.note, paymentMethod = draft.paymentMethod
            )
            AssistantEntrySource.PHOTO -> edits.entries.saveScannedInvoice(
                draft.note, draft.date, draft.accountId, draft.lines, attachment, draft.type, "", draft.minuteOfDay, draft.paymentMethod
            )
        }
        val result = outcome(SavedRecordKind.TRANSACTION, ledger.state.transactions.firstOrNull { it.id !in known }?.id)
        return if (result.saved && draft.imageUri != null && attachment == null) result.copy(detail = "The photo was not attached.") else result
    }

    private val amountMissing = CardOutcome(false, "The accounts hold different currencies. Open Review and add the amount in the other currency.")

    private fun needsAmount(account: String, currency: String, entered: Long? = null) = entered == null && referenceCurrency(ledger.state, account) != currency

    /** Whether a change would leave an entry between two currencies without its real amount. */
    private fun needsAmount(command: LedgerCommand): Boolean {
        val home = homeCurrency(ledger.state)
        return when (command) {
            is LedgerCommand.SaveTransfer -> command.item.let { needsAmount(it.toAccount, referenceCurrency(ledger.state, it.fromAccount), it.receivedMinor) }
            is LedgerCommand.SaveLoanPayment -> command.item.let { payment ->
                ledger.state.loans.firstOrNull { it.id == payment.loanId }?.let { needsAmount(payment.account, referenceCurrency(ledger.state, it.account), payment.accountAmountMinor) } == true
            }
            is LedgerCommand.SaveInvestmentEntry -> command.item.let { entry -> entry.personalAccountId?.let { needsAmount(it, home, entry.accountAmountMinor) } == true }
            is LedgerCommand.SaveSharedEntry -> command.item.let { it.paidBy == ledger.state.ownerName && needsAmount(it.account, home, it.accountAmountMinor) }
            is LedgerCommand.SaveSettlement -> command.item.let { settlement -> settlement.account?.let { needsAmount(it, home, settlement.accountAmountMinor) } == true }
            else -> false
        }
    }

    private fun outcome(kind: SavedRecordKind, id: String?, refusal: String = "") =
        if (id == null) CardOutcome(false, refusal) else CardOutcome(true, record = SavedRecordRef(kind, id))

    /** Runs a change card through the app's own save or delete, with all their checks and side effects. */
    private fun applyChange(command: LedgerCommand): CardOutcome {
        if (needsAmount(command)) return amountMissing
        val before = ledger.state
        when (command) {
            is LedgerCommand.SaveTransaction -> command.item.let { t ->
                edits.entries.saveTransaction(t.id, t.amountMinor, t.type, t.category, t.account, LocalDate.ofEpochDay(t.epochDay), t.note, t.expenseSetId, t.attachments, t.lineItems, t.minuteOfDay, t.paymentMethod)
            }
            is LedgerCommand.SaveTransfer -> command.item.let { edits.entries.saveTransfer(it.id, it.amountMinor, it.fromAccount, it.toAccount, LocalDate.ofEpochDay(it.epochDay), it.note, it.receivedMinor) }
            is LedgerCommand.SaveLoanPayment -> command.item.let {
                edits.loans.saveLoanPayment(it.loanId, it.id, it.amountMinor, it.principalMinor, it.interestMinor, it.account, LocalDate.ofEpochDay(it.epochDay), it.note, it.scheduledDueEpochDay, it.accountAmountMinor)
            }
            is LedgerCommand.SaveLoanDetails -> if (!edits.loans.saveDetails(command.item)) return CardOutcome(false, "That loan no longer exists.")
            is LedgerCommand.SaveInvestmentEntry -> command.item.let {
                edits.investments.saveInvestmentEntry(it.id, it.investmentId, it.type, it.amountMinor, it.category, it.personalAccountId, it.investmentAccountId, it.toInvestmentAccountId,
                    it.basisMinor, it.principalMinor, it.counterparty, LocalDate.ofEpochDay(it.epochDay), it.note, it.attachments, it.accountAmountMinor)
            }
            is LedgerCommand.SaveSharedEntry -> command.item.let {
                edits.groups.saveSharedEntry(command.groupId, it.id, it.title, it.amountMinor, it.type, it.category, it.account, it.paidBy, it.participants, LocalDate.ofEpochDay(it.epochDay), it.note, it.attachments, it.accountAmountMinor)
            }
            is LedgerCommand.SaveSettlement -> command.item.let { edits.groups.saveSettlement(command.groupId, it.id, it.from, it.to, it.amountMinor, LocalDate.ofEpochDay(it.epochDay), it.account, it.accountAmountMinor) }
            is LedgerCommand.SaveSchedule -> command.item.let {
                edits.schedules.saveScheduledPayment(it.id, it.title, it.amountMinor, it.category, it.account, LocalDate.ofEpochDay(it.startEpochDay), it.intervalCount, it.intervalUnit, it.reminderDaysBefore, it.note, it.active)
            }
            is LedgerCommand.SaveBudget -> edits.budgets.saveBudget(command.originalCategory, command.item.category, command.item.monthlyLimitMinor)
            is LedgerCommand.Delete -> deleteByRef(command.ref)
        }
        return if (LedgerRecords.diff(before, ledger.state).isNotEmpty()) CardOutcome(true)
        else CardOutcome(false, "Nothing changed; the entry may have been edited or removed meanwhile.")
    }

    /** Deletes the record a read-tool ref points to, through the screen's own delete. */
    private fun deleteByRef(ref: String) {
        val key = ref.substringAfter(':')
        when (ref.substringBefore(':')) {
            "personal" -> edits.entries.deleteTransaction(key)
            "transfer" -> edits.entries.deleteTransfer(key)
            "loan" -> edits.loans.deleteLoan(key)
            "loan-payment" -> edits.loans.deleteLoanPayment(key)
            "investment" -> edits.investments.deleteInvestmentEntry(key)
            "group" -> edits.groups.deleteSharedEntry(key.substringBefore(':'), key.substringAfter(':'))
            "settlement" -> edits.groups.deleteSettlement(key.substringBefore(':'), key.substringAfter(':'))
            "schedule" -> edits.schedules.deleteScheduledPayment(key)
            "budget" -> edits.budgets.deleteBudget(key)
        }
    }

    /** A basic setting the assistant changed, in the words of [AssistantSettings]. */
    fun applySetting(key: String, value: String): Boolean {
        fun panels(change: HomePanelPreferences.(Boolean) -> HomePanelPreferences) = edits.preferences.updateHomePanels(ledger.state.homePanels.change(value == "on"))
        when (key) {
            "name" -> edits.preferences.updateOwnerName(value)
            "currency" -> return edits.preferences.updateCurrency(value)
            "color" -> AppColorTheme.entries.firstOrNull { it.name.equals(value, true) }?.let(edits.preferences::updateColorTheme) ?: return false
            "mode" -> edits.preferences.updateBaseTheme(when (value) { "light" -> AppBaseTheme.LIGHT; "dark" -> AppBaseTheme.DARK; else -> AppBaseTheme.SYSTEM })
            "month_start" -> edits.preferences.updateMonthStartDay(value.toIntOrNull() ?: return false)
            "scan_mode" -> edits.preferences.updateInvoiceScanMode(if (value == "vision") InvoiceScanMode.LOCAL_VISION_AI else InvoiceScanMode.ENHANCED_OCR)
            "cash_needed" -> panels { copy(showCashRequirement = it) }
            "upcoming" -> panels { copy(showUpcomingPayments = it) }
            "investments" -> panels { copy(showInvestments = it) }
            "balances" -> panels { copy(showAccountBalances = it) }
            "credit_cards" -> panels { copy(showCreditCards = it) }
            "loans" -> panels { copy(showLoans = it) }
            "subscriptions" -> panels { copy(showSubscriptions = it) }
            "budgets" -> panels { copy(showCurrentCycleBudgets = it) }
            "spending_chart" -> panels { copy(showSpendingChart = it) }
            else -> return false
        }
        return AssistantSettings.current(ledger.state, key) == value
    }

    /**
     * Puts back what an assistant change replaced, or returns the reason why not. It refuses when a record or
     * setting changed again since, so Undo never wipes out a later edit.
     */
    fun undo(undo: AssistantUndo): String? {
        val key = undo.settingKey
        if (key != null) {
            if (AssistantSettings.current(ledger.state, key) != undo.settingAfter) return "Undo skipped: ${AssistantSettings.label(key)} was changed again after this."
            return if (undo.settingBefore != null && applySetting(key, undo.settingBefore)) null else "Venusta could not undo this setting."
        }
        val restore = LedgerRecords.restore(undo.records, ledger.state)
            ?: return "Undo skipped: this entry was changed again after this, and Undo would overwrite that. Change it in the app instead."
        return if (ledger.update(restore.operations, restore.transform)) null else "Venusta could not undo this change."
    }
}
