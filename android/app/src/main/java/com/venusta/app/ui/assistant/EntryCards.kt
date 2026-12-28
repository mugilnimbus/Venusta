package com.venusta.app.ui.assistant

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.venusta.app.assistant.AssistantChangeAction
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.assistant.AssistantEntrySource
import com.venusta.app.assistant.AssistantRecordChange
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.assistant.compactLines
import com.venusta.app.assistant.currency
import com.venusta.app.assistant.savedEntryView
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.accountName
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.money
import com.venusta.app.ui.GradientButton
import com.venusta.app.ui.glass
import com.venusta.app.ui.invoice.NewCategoryQuestion
import com.venusta.app.ui.theme.IncomeGreen
import com.venusta.app.ui.theme.VenustaVisuals

/** Undo for an assistant change, kept until the chat is cleared. */
@Composable
internal fun UndoLine(undone: Boolean, busy: Boolean, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        TextButton(onClick = onUndo, enabled = !undone && !busy) {
            Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(18.dp))
            Text(if (undone) "  Undone" else "  Undo")
        }
    }
}

/**
 * A change to the ledger the assistant prepared: an edit, a delete, or a new record of a kind
 * without its own entry card. It shows each field as it is and as it will be; nothing changes
 * until the user taps the button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChangeCard(
    draft: AssistantEntryDraft,
    change: AssistantRecordChange,
    busy: Boolean,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onEdit: (() -> Unit)? = null
) {
    val delete = change.action == AssistantChangeAction.DELETE
    val edge = if (delete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).border(1.dp, edge.copy(alpha = .4f), RoundedCornerShape(24.dp))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (change.action) {
                        AssistantChangeAction.DELETE -> Icons.Default.Delete
                        AssistantChangeAction.EDIT -> Icons.Default.Edit
                        AssistantChangeAction.ADD -> Icons.Default.EditNote
                    },
                    null, tint = if (delete) edge else LocalContentColor.current
                )
                Text("  " + change.title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            }
            Text(change.subject, style = MaterialTheme.typography.bodyMedium)
            change.rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(row.label, Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Column(Modifier.weight(1f)) {
                        when {
                            row.before != null && row.after != null -> {
                                Text(row.before, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted, textDecoration = TextDecoration.LineThrough)
                                Text(row.after, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            row.after != null -> Text(row.after, style = MaterialTheme.typography.bodyMedium)
                            else -> Text(row.before.orEmpty(), style = MaterialTheme.typography.bodyMedium, textDecoration = if (delete) TextDecoration.LineThrough else null)
                        }
                    }
                }
            }
            if (draft.warnings.isNotEmpty()) {
                Text("Check first", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                draft.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (delete) Button(
                    onClick = onSave, enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text("Delete") }
                else GradientButton(if (change.action == AssistantChangeAction.ADD) "Save" else "Save change", onClick = onSave, enabled = !busy)
                if (onEdit != null) OutlinedButton(onClick = onEdit, enabled = !busy) { Text("Edit") }
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
            }
            Text("You can undo this from the chat.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The entry the assistant prepared. Nothing is saved until the user taps Save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryDraftCard(
    draft: AssistantEntryDraft,
    homeCurrency: String,
    accounts: List<FinancialAccount>,
    busy: Boolean,
    onSave: () -> Unit,
    onReview: () -> Unit,
    onCancel: () -> Unit,
    onAccount: (String) -> Unit,
    categories: List<String>,
    onCategory: (proposal: String, chosen: String) -> Unit
) {
    val currencyCode = draft.currency(accounts, homeCurrency)
    var accountMenu by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .35f), RoundedCornerShape(24.dp))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (draft.source == AssistantEntrySource.PHOTO) Icons.Default.ReceiptLong else Icons.Default.EditNote, null)
                val loan = draft.loan
                Text(
                    when (draft.kind) {
                        AssistantEntryKind.LOAN -> if (loan?.direction == LoanDirection.BORROWED) "  New loan · you borrowed" else "  New loan · you lent"
                        AssistantEntryKind.LOAN_PAYMENT -> if (draft.loanPayment?.direction == LoanDirection.BORROWED) "  Loan payment · you pay back" else "  Loan payment · paid back to you"
                        AssistantEntryKind.INVESTMENT -> if (draft.investment?.investmentId == null) "  New investment" else "  Money into an investment"
                        AssistantEntryKind.TRANSFER -> "  Transfer between your accounts"
                        AssistantEntryKind.INCOME -> "  New income"
                        AssistantEntryKind.EXPENSE -> "  New expense"
                        AssistantEntryKind.CHANGE -> "  " + (draft.change?.title ?: "Change")
                        AssistantEntryKind.SETTING -> "  Setting"
                    },
                    Modifier.weight(1f), fontWeight = FontWeight.Bold
                )
                Text(
                    money(draft.amountMinor, currencyCode),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    // A loan is debt, not earnings, so it never shows in the income colour.
                    color = if (draft.kind == AssistantEntryKind.INCOME) IncomeGreen else MaterialTheme.colorScheme.onSurface
                )
            }
            if (draft.note.isNotBlank()) Text(draft.note.lineSequence().first(), style = MaterialTheme.typography.bodyMedium)
            when (draft.kind) {
                AssistantEntryKind.LOAN -> draft.loan?.let { loan ->
                    DetailRow(if (loan.direction == LoanDirection.BORROWED) "From" else "To", loan.counterparty)
                    loan.dueDate?.let { DetailRow("Repay by", it.toString()) }
                    DetailRow("Plan", if (loan.dueDate == null) "Running account, no due date" else "One repayment, no interest")
                }
                AssistantEntryKind.LOAN_PAYMENT -> draft.loanPayment?.let { DetailRow("Loan with", it.counterparty) }
                AssistantEntryKind.INVESTMENT -> draft.investment?.let { DetailRow("Investment", it.name) }
                AssistantEntryKind.TRANSFER -> Unit // "To" follows the From account below.
                else -> DetailRow("Category", draft.suggestedNewCategory?.let { "$it (new)" } ?: draft.category)
            }
            DetailRow("Date", draft.date.toString())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (draft.kind == AssistantEntryKind.TRANSFER) "From" else "Account", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Box {
                    TextButton(onClick = { accountMenu = true }, enabled = !busy) {
                        Text(draft.accountName.ifBlank { "Choose account" })
                        Icon(Icons.Default.ArrowDropDown, "Change account")
                    }
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        accounts.filter { it.active }.forEach { account ->
                            DropdownMenuItem(text = { Text(account.name) }, onClick = { accountMenu = false; onAccount(account.id) })
                        }
                    }
                }
            }
            if (draft.kind == AssistantEntryKind.TRANSFER) DetailRow("To", draft.toAccountName)
            draft.receivedMinor?.let { DetailRow("Received", money(it, accounts.currencyOf(draft.toAccountId, homeCurrency))) }
            if (draft.lines.size > 1) {
                HorizontalDivider()
                draft.lines.forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        Text("${line.description} · ${line.category}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text(money(line.amountMinor, currencyCode), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (draft.source == AssistantEntrySource.PHOTO) {
                AssistChip(
                    onClick = {}, enabled = false,
                    leadingIcon = { Icon(if (draft.totalCrossChecked) Icons.Default.Verified else Icons.Default.Info, null, Modifier.size(18.dp)) },
                    label = { Text(if (draft.totalCrossChecked) "Total confirmed by two separate reads" else "Total read once; check it") }
                )
            }
            if (draft.warnings.isNotEmpty()) {
                Text("Check first", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                draft.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            draft.pendingCategory?.let { name ->
                NewCategoryQuestion(
                    name, draft.lines.filter { it.suggestedNewCategory.equals(name, true) }.map { it.description }, categories, enabled = !busy
                ) { onCategory(name, it) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Save", onClick = onSave, enabled = draft.canSaveDirectly && !busy)
                OutlinedButton(onClick = onReview, enabled = !busy) { Text("Review and edit") }
                TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
            }
            if (!draft.canSaveDirectly) Text(
                if (draft.pendingCategory != null) "Choose the category before saving." else "Open Review to check the details before saving.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A saved entry, shown from the ledger as it is now, with Edit opening the normal editor. */
@Composable
internal fun SavedEntryCard(ref: SavedRecordRef, ledger: FinanceState, busy: Boolean, onEdit: () -> Unit) {
    val view = remember(ref, ledger) { savedEntryView(ref, ledger) }
    val lines = remember(view) { view?.compactLines() }
    Row(
        Modifier.widthIn(max = 360.dp).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.CheckCircle, "Saved", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (view == null || lines == null) {
                Text("Saved entry removed", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("It is no longer in your ledger.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(lines.first, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        money(view.amountMinor, view.currencyCode), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                        color = if (view.income) IncomeGreen else MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(lines.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (view != null) IconButton(onClick = onEdit, enabled = !busy, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.Edit, "Edit saved entry", Modifier.size(18.dp), tint = VenustaVisuals.accents.muted)
        }
    }
}

@Composable
internal fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}
