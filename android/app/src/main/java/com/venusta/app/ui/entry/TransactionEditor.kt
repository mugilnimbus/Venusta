package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.ExpenseSet
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.incomeCategories
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.Pill
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.categoryIcon
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate
import java.util.UUID

data class TransactionDraft(
    val amountMinor: Long, val type: TransactionType, val category: String, val account: String,
    val date: LocalDate, val note: String, val expenseSetId: String?, val attachments: List<EntryAttachment>,
    val lineItems: List<TransactionLineItem>, val minuteOfDay: Int?, val paymentMethod: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionEditorSheet(
    homeCurrency: String,
    customExpenseCategories: List<String>,
    customIncomeCategories: List<String> = emptyList(),
    expenseSets: List<ExpenseSet>,
    accounts: List<FinancialAccount>,
    existing: Transaction? = null,
    initialExpenseSetId: String? = null,
    onDismiss: () -> Unit,
    /** Categories and account ids used lately, newest first; they lead the pickers. */
    recentCategories: List<String> = emptyList(),
    recentAccounts: List<String> = emptyList(),
    onSave: (TransactionDraft) -> Unit
) {
    val draft = rememberEntryDraft("transaction", existing?.id, if (existing == null) initialExpenseSetId?.ifBlank { null } else null)
    var type by draft.remember("type") { mutableStateOf(existing?.type ?: TransactionType.EXPENSE) }
    var amount by draft.remember("amount") { mutableStateOf(existing?.let { minorInput(it.amountMinor) }.orEmpty()) }
    var category by draft.remember("category") { mutableStateOf(existing?.category ?: expenseCategories.first()) }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.epochDay) } ?: LocalDate.now()) }
    var setId by draft.remember("setId") { mutableStateOf(existing?.expenseSetId ?: initialExpenseSetId) }
    var attachments by draft.remember("attachments") { mutableStateOf(existing?.attachments.orEmpty()) }
    var lineItems by draft.remember("lineItems") { mutableStateOf(existing?.lineItems.orEmpty()) }
    var itemized by draft.remember("itemized") { mutableStateOf(existing?.lineItems?.isNotEmpty() == true) }
    var timeText by draft.remember("timeText") { mutableStateOf(existing?.minuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty()) }
    var paymentMethod by draft.remember("paymentMethod") { mutableStateOf(existing?.paymentMethod.orEmpty()) }
    val currencyCode = accounts.currencyOf(account, homeCurrency)
    val validAmount = parseMinor(amount)?.let { it > 0 } == true
    val categories = (if (type == TransactionType.EXPENSE) (expenseCategories + customExpenseCategories).distinct() else (incomeCategories + customIncomeCategories).distinct())
        .sortedBy { name -> recentCategories.indexOf(name).let { if (it < 0) Int.MAX_VALUE else it } }
    val lineItemsValid = !itemized || (lineItems.isNotEmpty() && lineItems.all { it.description.isNotBlank() && it.category.isNotBlank() && it.amountMinor > 0 } && lineItems.sumOf { it.amountMinor } == parseMinor(amount))

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "New transaction" else "Edit transaction",
            actionLabel = when {
                existing != null -> "Save changes"
                validAmount -> "Save ${money(parseMinor(amount)!!, currencyCode)}"
                else -> "Save"
            },
            actionEnabled = validAmount && lineItemsValid && (timeText.isBlank() || parseMinuteOfDay(timeText) != null),
            onAction = { onSave(TransactionDraft(parseMinor(amount)!!, type, category, account, date, note, setId, attachments, if (itemized) lineItems else emptyList(), parseMinuteOfDay(timeText), paymentMethod)) }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Expense", type == TransactionType.EXPENSE, { type = TransactionType.EXPENSE; category = expenseCategories.first(); lineItems = lineItems.map { it.copy(category = expenseCategories.first()) } }, Modifier.weight(1f))
                Pill("Income", type == TransactionType.INCOME, { type = TransactionType.INCOME; category = incomeCategories.first(); lineItems = lineItems.map { it.copy(category = incomeCategories.first()) } }, Modifier.weight(1f))
            }
            AmountHero(amount, { amount = it }, currencyCode, isError = amount.isNotBlank() && !validAmount, focusOnOpen = existing == null && amount.isBlank())
            var pickingDate by remember { mutableStateOf(false) }
            var pickingSet by remember { mutableStateOf(false) }
            var pickingCategory by remember { mutableStateOf(false) }
            var pickingAccount by remember { mutableStateOf(false) }
            val categoryOptions = remember(categories, category) { categoryChoices((categories + category).distinct()) }
            val accountOptions = remember(accounts, account) { accountChoices(accounts, account) }
            DetailsGroup {
                PickerLine("Category", categoryOptions.firstOrNull { it.id == category }, divider = false) { pickingCategory = true }
                PickerLine(if (type == TransactionType.EXPENSE) "Paid from" else "Received into", accountOptions.firstOrNull { it.id == account }) { pickingAccount = true }
                DetailLine(Icons.Default.CalendarToday, "Date", onClick = { pickingDate = true }) { LineValue(friendlyDate(date)) }
            }
            DetailsGroup {
                DetailLine(Icons.Default.EditNote, "Note", divider = false) { LineField("Note", note, { note = it.take(2000) }, "Add", singleLine = false) }
                DetailLine(Icons.Default.Schedule, "Time") {
                    LineField("Time", timeText, { timeText = it.take(5) }, "Add", isError = timeText.isNotBlank() && parseMinuteOfDay(timeText) == null, keyboardType = KeyboardType.Number)
                }
                DetailLine(Icons.Default.CreditCard, "Paid with") { LineField("Paid with", paymentMethod, { paymentMethod = it.take(80) }, "Add") }
                FilesLine(attachments, { attachments = it })
                if (expenseSets.isNotEmpty()) DetailLine(Icons.Default.FolderSpecial, "Expense set", onClick = { pickingSet = true }) {
                    Box {
                        LineValue(expenseSets.firstOrNull { it.id == setId }?.name ?: "None", prompt = setId == null)
                        DropdownMenu(expanded = pickingSet, onDismissRequest = { pickingSet = false }) {
                            DropdownMenuItem(text = { Text("None") }, onClick = { setId = null; pickingSet = false })
                            expenseSets.forEach { set -> DropdownMenuItem(text = { Text(set.name) }, onClick = { setId = set.id; pickingSet = false }) }
                        }
                    }
                }
                DetailLine(Icons.AutoMirrored.Filled.CallSplit, "Split into items", onClick = null) {
                    Switch(checked = itemized, onCheckedChange = { checked ->
                        itemized = checked
                        if (checked && lineItems.isEmpty()) {
                            lineItems = listOf(TransactionLineItem(UUID.randomUUID().toString(), "Item", parseMinor(amount) ?: 0L, category))
                        }
                    })
                }
            }
            if (pickingDate) DatePickerPopup(date, { date = it }) { pickingDate = false }
            if (pickingCategory) ChoicePickerSheet(
                "Category", categoryOptions, category, recentCategories, onDismiss = { pickingCategory = false },
                allowNew = { PickerChoice(it, it, categoryIcon(it)) }
            ) { category = it.id }
            if (pickingAccount) ChoicePickerSheet(
                if (type == TransactionType.EXPENSE) "Paid from" else "Received into", accountOptions, account, recentAccounts,
                onDismiss = { pickingAccount = false }
            ) { account = it.id }
            if (itemized) {
                lineItems.forEach { line ->
                    ManualLineItemEditor(
                        draft = draft,
                        line = line,
                        currencyCode = currencyCode,
                        categories = categories,
                        onChange = { changed -> lineItems = lineItems.map { if (it.id == line.id) changed else it } },
                        onDelete = { lineItems = lineItems.filterNot { it.id == line.id } }
                    )
                }
                OutlinedButton(onClick = {
                    val remainder = ((parseMinor(amount) ?: 0L) - lineItems.sumOf { it.amountMinor }).coerceAtLeast(0L)
                    lineItems = lineItems + TransactionLineItem(UUID.randomUUID().toString(), "New item", remainder, category)
                }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Add item") }
                val difference = (parseMinor(amount) ?: 0L) - lineItems.sumOf { it.amountMinor }
                Text(
                    if (difference == 0L && lineItems.isNotEmpty()) "Items equal the transaction total." else "Items must equal the transaction total. Difference: ${money(kotlin.math.abs(difference), currencyCode)}",
                    color = if (difference == 0L && lineItems.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun ManualLineItemEditor(
    draft: EntryDraft,
    line: TransactionLineItem,
    currencyCode: String,
    categories: List<String>,
    onChange: (TransactionLineItem) -> Unit,
    onDelete: () -> Unit
) {
    var amountText by draft.remember("line-amount:${line.id}") { mutableStateOf("%.2f".format(line.amountMinor / 100.0)) }
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            OutlinedTextField(line.description, { onChange(line.copy(description = it.take(160))) }, label = { Text("Item") }, modifier = Modifier.weight(1f))
            IconButton(onClick = onDelete) { Icon(Icons.Default.DeleteOutline, "Remove item") }
        }
        OutlinedTextField(
            amountText,
            { value -> amountText = value; onChange(line.copy(amountMinor = parseMinor(value) ?: 0L)) },
            label = { Text("Item amount") },
            prefix = { Text("$currencyCode ") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Text("Item category", style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(categories) { option -> Pill(option, line.category == option, { onChange(line.copy(category = option)) }) }
        }
    }
}
