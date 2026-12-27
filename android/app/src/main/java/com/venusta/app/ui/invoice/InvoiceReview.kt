package com.venusta.app.ui.invoice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinancialAccount
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceDates
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.invoice.InvoiceParser
import com.venusta.app.invoice.ScannedRecordType
import com.venusta.app.ledger.money
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.entry.ChoicePickerSheet
import com.venusta.app.ui.entry.DateSelector
import com.venusta.app.ui.entry.EntryDraft
import com.venusta.app.ui.entry.categoryChoices
import com.venusta.app.ui.theme.IncomeGreen

@Composable
internal fun InvoiceReview(
    draft: EntryDraft,
    analysis: InvoiceAnalysis,
    currencyCode: String,
    categories: List<String>,
    accounts: List<FinancialAccount>,
    account: String,
    attachmentWarning: String?,
    onAccount: (String) -> Unit,
    onAnalysis: (InvoiceAnalysis) -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier
) {
    var timeText by draft.remember("review:time") {
        mutableStateOf(analysis.transactionMinuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty())
    }
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            AppCard(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    analysis.merchant, { onAnalysis(analysis.copy(merchant = it.take(100))) },
                    label = { Text("Merchant") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                DateSelector("Invoice date", analysis.date, { onAnalysis(analysis.copy(date = it)) })
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { value ->
                            timeText = value.take(5)
                            // An unreadable time is left out rather than silently keeping the old time.
                            onAnalysis(analysis.copy(transactionMinuteOfDay = if (value.isBlank()) null else InvoiceDates.parseTimeMinute(value)))
                        },
                        label = { Text("Time") },
                        placeholder = { Text("14:32") },
                        supportingText = { Text(if (timeText.isNotBlank() && InvoiceDates.parseTimeMinute(timeText) == null) "Use HH:MM, or it is left out" else "Optional") },
                        isError = timeText.isNotBlank() && InvoiceDates.parseTimeMinute(timeText) == null,
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = analysis.paymentMethod,
                        onValueChange = { onAnalysis(analysis.copy(paymentMethod = it.take(80))) },
                        label = { Text("Payment method") },
                        placeholder = { Text("Card / cash") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text("Paid from", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(accounts.filter { it.active || it.id == account }, key = { it.id }) { item ->
                        FilterChip(selected = account == item.id, onClick = { onAccount(item.id) }, label = { Text(item.name) })
                    }
                }
            }
        }
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("What kind of record is this?", fontWeight = FontWeight.Bold)
                Text(
                    "Local AI suggestion: ${analysis.suggestedRecordType.label} • ${(analysis.recordTypeConfidence * 100).toInt()}% • ${analysis.recordTypeReason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ScannedRecordType.entries) { type ->
                        FilterChip(
                            selected = analysis.suggestedRecordType == type,
                            onClick = { onAnalysis(analysis.copy(suggestedRecordType = type, recordTypeConfidence = 1f, recordTypeReason = "Confirmed during review")) },
                            label = { Text(type.label) }
                        )
                    }
                }
                if (analysis.suggestedRecordType !in setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME)) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This cannot be posted as a normal payment. Use its dedicated Add flow so debt, recurrence, or both sides of a transfer are calculated correctly.",
                        color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Review recognised items", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("All items stay inside one payment. Check the amounts and categories.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onRescan) { Text("Scan again") }
            }
        }
        items(analysis.lines, key = { it.id }) { line ->
            InvoiceLineEditor(
                draft = draft,
                line = line,
                currencyCode = currencyCode,
                categories = categories,
                onChange = { changed ->
                    onAnalysis(analysis.copy(lines = analysis.lines.map { if (it.id == line.id) changed else it }))
                },
                onDelete = { onAnalysis(analysis.copy(lines = analysis.lines.filterNot { it.id == line.id })) }
            )
        }
        item {
            val difference = (analysis.totalMinor - analysis.allocatedMinor).coerceAtLeast(0)
            OutlinedButton(
                onClick = {
                    val fallback = categories.firstOrNull { it.equals("Other", true) } ?: categories.first()
                    onAnalysis(analysis.copy(lines = analysis.lines + InvoiceLineCandidate(
                        description = "Missing invoice item",
                        amountMinor = difference,
                        category = fallback,
                        confidence = 0f,
                        categoryReason = "Added for manual review",
                        source = CategorySuggestionSource.USER_REVIEW
                    )))
                },
                enabled = analysis.lines.size < InvoiceParser.MAX_ITEMS,
                modifier = Modifier.fillMaxWidth()
            ) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Add missing item") }
        }
        item {
            var totalText by draft.remember("review:total") { mutableStateOf("%.2f".format(analysis.totalMinor / 100.0)) }
            AppCard(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    totalText,
                    {
                        totalText = it
                        onAnalysis(analysis.copy(totalMinor = InvoiceParser.parseAmountMinor(it)?.coerceAtLeast(0) ?: 0, totalUnconfirmed = false))
                    },
                    label = { Text("Printed invoice total") }, prefix = { Text("$currencyCode ") },
                    supportingText = { Text("Correct this if OCR read the printed total incorrectly") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Reviewed items", fontWeight = FontWeight.SemiBold)
                    Text(money(analysis.allocatedMinor, currencyCode), fontWeight = FontWeight.Bold)
                }
                val difference = analysis.totalMinor - analysis.allocatedMinor
                Text(
                    if (analysis.totalMinor <= 0L) "No total was read. Enter it and add the items, or scan a sharper photo." else if (difference == 0L) (if (analysis.totalUnconfirmed) "Balanced exactly." else "Balanced exactly. Ready to save.") else "Difference: ${money(kotlin.math.abs(difference), currencyCode)}. Edit the item amounts until they equal the invoice total.",
                    color = if (analysis.balancesExactly) IncomeGreen else MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
                if (analysis.totalUnconfirmed) {
                    Text("The total was missing or hard to read. Compare it with the invoice.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { onAnalysis(analysis.copy(totalUnconfirmed = false)) }, modifier = Modifier.fillMaxWidth()) { Text("The total is right") }
                }
            }
        }
        if (analysis.warnings.isNotEmpty() || attachmentWarning != null) item {
            AppCard(Modifier.fillMaxWidth()) {
                Text("Found while reading the invoice", fontWeight = FontWeight.Bold)
                Text("These notes come from the scan. The balance line above shows the current state.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                analysis.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                attachmentWarning?.let { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InvoiceLineEditor(
    draft: EntryDraft,
    line: InvoiceLineCandidate,
    currencyCode: String,
    categories: List<String>,
    onChange: (InvoiceLineCandidate) -> Unit,
    onDelete: () -> Unit
) {
    var categoryMenu by remember { mutableStateOf(false) }
    var amountText by draft.remember("review:line:${line.id}") { mutableStateOf("%.2f".format(line.amountMinor / 100.0)) }
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            OutlinedTextField(
                line.description, { onChange(line.copy(description = it.take(160), source = CategorySuggestionSource.USER_REVIEW)) },
                label = { Text("Item") }, modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDelete) { Icon(Icons.Default.DeleteOutline, "Remove item") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            OutlinedTextField(
                amountText,
                {
                    amountText = it
                    val value = InvoiceParser.parseAmountMinor(it)?.takeIf { parsed -> parsed > 0 } ?: 0
                    onChange(line.copy(amountMinor = value, source = CategorySuggestionSource.USER_REVIEW))
                },
                label = { Text("Amount") }, prefix = { Text("$currencyCode ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                modifier = Modifier.weight(1f)
            )
            ExposedDropdownMenuBox(expanded = categoryMenu, onExpandedChange = { categoryMenu = it }, modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    line.category, {}, readOnly = true, label = { Text("Category") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(categoryMenu) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                        .fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                    categories.forEach { category -> DropdownMenuItem(text = { Text(category) }, onClick = {
                        categoryMenu = false
                        onChange(line.copy(category = category, suggestedNewCategory = null, confidence = 1f, categoryReason = "Confirmed during review", source = CategorySuggestionSource.USER_REVIEW))
                    }) }
                }
            }
        }
        Text(
            if (line.source == CategorySuggestionSource.USER_REVIEW) line.categoryReason
            else "${if (line.source == CategorySuggestionSource.ON_DEVICE_LLM) "Local model" else "Private matcher"} • ${(line.confidence * 100).toInt()}% • ${line.categoryReason}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        line.suggestedNewCategory?.let { suggestion ->
            Spacer(Modifier.height(6.dp))
            AssistChip(
                onClick = { onChange(line.copy(category = suggestion, suggestedNewCategory = null, confidence = 1f, categoryReason = "New category accepted during review", source = CategorySuggestionSource.USER_REVIEW)) },
                label = { Text("Use new category: $suggestion") },
                leadingIcon = { Icon(Icons.Default.Add, null) }
            )
        }
    }
}

/** What the user is asked when the model names a category that does not exist: accept it, or choose an existing one. */
@Composable
internal fun NewCategoryQuestion(name: String, items: List<String>, categories: List<String>, enabled: Boolean = true, onChoose: (String) -> Unit) {
    var choosing by remember(name) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "No category fits " + (if (items.isEmpty()) "this entry" else items.take(3).joinToString() + if (items.size > 3) " and ${items.size - 3} more" else "") + ". Add “$name”, or choose one you already have?",
            style = MaterialTheme.typography.bodyMedium
        )
        Button(onClick = { onChoose(name) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Add “$name”") }
        OutlinedButton(onClick = { choosing = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Choose existing") }
    }
    if (choosing) ChoicePickerSheet("Category", remember(categories) { categoryChoices(categories) }, null, emptyList(), onDismiss = { choosing = false }) { choosing = false; onChoose(it.id) }
}

@Composable
internal fun NewCategoryDialog(name: String, items: List<String>, categories: List<String>, onLater: () -> Unit, onChoose: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onLater, title = { Text("New category?") }, confirmButton = {},
        text = { NewCategoryQuestion(name, items, categories, onChoose = onChoose) }
    )
}
