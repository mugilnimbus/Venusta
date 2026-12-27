package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.incomeCategories
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.Pill
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate

data class SharedEntryDraft(
    val title: String, val amountMinor: Long, val type: TransactionType, val category: String,
    val account: String, val paidBy: String, val participants: List<String>, val date: LocalDate, val note: String,
    val attachments: List<EntryAttachment>, val accountAmountMinor: Long?
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SharedEntryEditorSheet(group: FriendGroup, accounts: List<FinancialAccount>, customExpenseCategories: List<String> = emptyList(), customIncomeCategories: List<String> = emptyList(), existing: SharedExpense? = null, initialType: TransactionType = TransactionType.EXPENSE, currencyCode: String = "EUR", selfName: String? = null, onDismiss: () -> Unit, onSave: (SharedEntryDraft) -> Unit) {
    val draft = rememberEntryDraft("shared-entry", existing?.id, group.id)
    var type by draft.remember("type") { mutableStateOf(existing?.type ?: initialType) }
    var title by draft.remember("title") { mutableStateOf(existing?.title.orEmpty()) }
    var amount by draft.remember("amount") { mutableStateOf(existing?.let { minorInput(it.amountMinor) }.orEmpty()) }
    var category by draft.remember("category") { mutableStateOf(existing?.category ?: if (type == TransactionType.EXPENSE) expenseCategories.first() else incomeCategories.first()) }
    var categoryPicked by draft.remember("categoryPicked") { mutableStateOf(existing != null) }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    var payer by draft.remember("payer") { mutableStateOf(existing?.paidBy ?: defaultSharedPayer(group.members, selfName)) }
    var selected by draft.remember("selected") { mutableStateOf(existing?.participants?.toSet() ?: group.members.toSet()) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.epochDay) } ?: LocalDate.now()) }
    var attachments by draft.remember("attachments") { mutableStateOf(existing?.attachments.orEmpty()) }
    val categories = if (type == TransactionType.EXPENSE) (expenseCategories + customExpenseCategories).distinct() else (incomeCategories + customIncomeCategories).distinct()
    // The account matters only when the person using the app paid.
    val accountCurrency = if (payer == selfName) accounts.currencyOf(account, currencyCode) else currencyCode
    val accountAmount = rememberAccountAmount(draft, existing?.accountAmountMinor, parseMinor(amount), currencyCode, accountCurrency)
    val valid = title.isNotBlank() && parseMinor(amount)?.let { it > 0 } == true && selected.isNotEmpty() && accountAmount.complete
    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "New shared entry" else "Edit shared entry",
            actionLabel = when {
                existing != null -> "Save changes"
                parseMinor(amount)?.let { it > 0 } == true -> "Add ${money(parseMinor(amount)!!, currencyCode)} to ${group.name}"
                else -> "Add to group"
            },
            actionEnabled = valid,
            onAction = { onSave(SharedEntryDraft(title, parseMinor(amount)!!, type, category, account, payer, selected.toList(), date, note, attachments, accountAmount.minor)) }
        ) {
            val expense = type == TransactionType.EXPENSE
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Expense", expense, { type = TransactionType.EXPENSE; category = expenseCategories.first() }, Modifier.weight(1f))
                Pill("Income", !expense, { type = TransactionType.INCOME; category = incomeCategories.first() }, Modifier.weight(1f))
            }
            val amountMinor = parseMinor(amount)
            AmountHero(amount, { amount = it }, currencyCode, isError = amount.isNotBlank() && amountMinor?.let { it > 0 } != true, focusOnOpen = existing == null && amount.isBlank())
            if (amountMinor != null && amountMinor > 0 && selected.isNotEmpty()) {
                EditorHint("${money(amountMinor / selected.size, currencyCode)} each for ${selected.size} ${if (selected.size == 1) "person" else "people"}")
            }
            val memberChoices = remember(group.members) { group.members.map { PickerChoice(it, it, Icons.Default.Person) } }
            DetailsGroup {
                TextLine(Icons.Default.Label, if (expense) "What" else "Source", title, { value ->
                    title = value.take(160)
                    // Until the person picks a category, follow the one the title names: "Electricity" is Bills.
                    if (!categoryPicked) InvoiceCategories.categoryForTitle(title, categories)?.let { category = it }
                }, placeholder = if (expense) "Dinner" else "Refund", divider = false, isError = false)
                CategoryLine(categories, category) { category = it; categoryPicked = true }
                ChoiceLine(if (expense) "Paid by" else "Received by", memberChoices, payer) { payer = it }
                AccountLine("Account", accounts, account) { account = it }
                DateLine(date) { date = it }
            }
            accountAmount.Lines(if (expense) "Paid" else "Received")
            DetailsGroup {
                DetailLine(Icons.Default.Groups, if (expense) "Split between" else "Share between", divider = false) {
                    LineValue(if (selected.size == group.members.size) "Everyone" else "${selected.size} of ${group.members.size}")
                }
                FlowRow(Modifier.fillMaxWidth().padding(start = 48.dp, end = 14.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.members.forEach { member ->
                        FilterChip(
                            selected = member in selected,
                            onClick = { selected = if (member in selected) selected - member else selected + member },
                            label = { Text(member) }
                        )
                    }
                }
                if (selected.isEmpty()) EditorHint("Pick at least one person.", error = true)
                NoteLine(note, { note = it })
                FilesLine(attachments) { attachments = it }
            }
        }
    }
}

/** A new shared entry starts as paid by the person using the app, when they are in the group. */
internal fun defaultSharedPayer(members: List<String>, selfName: String?): String =
    selfName?.takeIf { it in members } ?: members.first()
