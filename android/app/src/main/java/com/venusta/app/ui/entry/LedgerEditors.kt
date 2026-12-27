package com.venusta.app.ui.entry

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.venusta.app.data.FinanceState
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.TransactionType
import com.venusta.app.edits.LedgerEdits
import com.venusta.app.ledger.expectedLoanPayment
import com.venusta.app.ledger.loanAccruedInterest
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.nextLoanDue
import com.venusta.app.ui.BudgetDialog
import com.venusta.app.ui.InvestmentEntryEditorSheet
import com.venusta.app.ui.SettlementEditorDialog
import java.time.LocalDate

/** Shows the open editor and saves what the user entered. [onSaved] gets the ledger from just before the save; [onClose] when the editor goes away. */
@Composable
internal fun LedgerEditors(open: OpenEditor, state: FinanceState, edits: LedgerEdits, onClose: () -> Unit, onSaved: (before: FinanceState) -> Unit) {
    fun save(write: () -> Unit) { write(); onSaved(state); onClose() }
    val accounts = state.financialAccounts
    val currency = state.currencyCode
    val id = open.recordId
    when (val content = open.content) {
        is EditorContent.Entry -> {
            // Categories and accounts used lately lead the choices in the editor.
            val latest = remember(state.transactions) { state.transactions.sortedByDescending { it.epochDay }.take(60) }
            TransactionEditorSheet(
                recentCategories = latest.map { it.category }.distinct(), recentAccounts = latest.map { it.account }.distinct(),
                homeCurrency = currency, customExpenseCategories = state.budgetedAndOwnCategories(), customIncomeCategories = state.ownCategories(TransactionType.INCOME),
                expenseSets = state.expenseSets, accounts = accounts, existing = content.item, initialExpenseSetId = content.expenseSetId,
                onDismiss = onClose,
                onSave = { save { edits.entries.saveTransaction(id, it.amountMinor, it.type, it.category, it.account, it.date, it.note, it.expenseSetId, it.attachments, it.lineItems, it.minuteOfDay, it.paymentMethod) } }
            )
        }
        is EditorContent.Transfer -> TransferDialog(accounts = accounts, existing = content.item, currencyCode = currency, onDismiss = onClose) { amount, from, to, date, note, received ->
            save { edits.entries.saveTransfer(id, amount, from, to, date, note, received) }
        }
        is EditorContent.LoanPlan -> LoanEditorSheet(currency, accounts, content.item, onDismiss = onClose) {
            save {
                edits.loans.saveLoan(
                    id, it.counterparty, it.direction, it.principalMinor, it.account, it.startDate, it.planType, it.annualInterestBps, it.termMonths, it.dueDay,
                    it.monthlyPaymentMinor, it.note, it.firstDueDate, it.reminderDaysBefore, it.customRepayments, it.paidInstallments, it.cashTreatment,
                    it.currentlyAvailableCashMinor, it.reconciledBalanceMinor, it.purpose, it.downPaymentMinor, it.interestMode
                )
            }
        }
        is EditorContent.Payment -> {
            val loan = content.loan
            val due = content.item?.scheduledDueEpochDay?.let(LocalDate::ofEpochDay) ?: nextLoanDue(loan, state)
            val expected = due?.let { expectedLoanPayment(loan, state, it) }
            val interest = due?.let { loanAccruedInterest(loan, state, it).coerceAtMost(expected ?: Long.MAX_VALUE) }
            LoanPaymentEditorSheet(loan, loanOutstandingPrincipal(loan, state), currency, accounts, content.item, due, expected, interest, onDismiss = onClose) {
                save { edits.loans.saveLoanPayment(loan.id, id, it.amountMinor, it.principalMinor, it.interestMinor, it.account, it.date, it.note, it.scheduledDueEpochDay, it.accountAmountMinor) }
            }
        }
        is EditorContent.Schedule -> ScheduledPaymentEditorSheet(homeCurrency = currency, customExpenseCategories = state.budgetedAndOwnCategories(), accounts = accounts, existing = content.item, onDismiss = onClose) {
            save { edits.schedules.saveScheduledPayment(id, it.title, it.amountMinor, it.category, it.account, it.startDate, it.intervalCount, it.intervalUnit, it.reminderDaysBefore, it.note, it.active) }
        }
        is EditorContent.Shared -> SharedEntryEditorSheet(
            group = content.group, accounts = accounts, currencyCode = currency, selfName = state.ownerName, customExpenseCategories = state.ownCategories(TransactionType.EXPENSE),
            customIncomeCategories = state.ownCategories(TransactionType.INCOME), existing = content.item, onDismiss = onClose
        ) {
            save { edits.groups.saveSharedEntry(content.group.id, id, it.title, it.amountMinor, it.type, it.category, it.account, it.paidBy, it.participants, it.date, it.note, it.attachments, it.accountAmountMinor) }
        }
        is EditorContent.GroupSettlement -> SettlementEditorDialog(content.group, content.item, currency, state.ownerName, accounts, onDismiss = onClose) { from, to, amount, date, account, accountAmount ->
            save { edits.groups.saveSettlement(content.group.id, id, from, to, amount, date, account, accountAmount) }
        }
        is EditorContent.InvestmentRecord -> InvestmentEntryEditorSheet(state, content.investment, content.item, onDismiss = onClose) {
            save {
                if (content.isNewInvestment) edits.investments.saveInvestment(content.investment.id, content.investment.name, InvestmentKind.PASSIVE, 10_000, it.date, "")
                edits.investments.saveInvestmentEntry(
                    id, content.investment.id, it.type, it.amountMinor, it.category, it.personalAccountId, it.investmentAccountId, it.toInvestmentAccountId,
                    it.basisMinor, it.principalMinor, it.counterparty, it.date, it.note, it.attachments, it.accountAmountMinor
                )
            }
        }
        is EditorContent.CategoryBudget -> BudgetDialog(content.item.category, content.item.monthlyLimitMinor, onClose) { category, amount ->
            save { edits.budgets.saveBudget(content.originalCategory, category, amount) }
        }
    }
}

private fun FinanceState.ownCategories(type: TransactionType) = categories.filter { it.type == type && it.active }.map { it.name }
private fun FinanceState.budgetedAndOwnCategories() = (budgets.map { it.category } + ownCategories(TransactionType.EXPENSE)).distinct()
