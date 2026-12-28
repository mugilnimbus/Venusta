package com.venusta.app.ui.invoice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinancialAccount
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceDates
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.invoice.InvoiceParser
import com.venusta.app.invoice.ScannedRecordType
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ui.CategoryBadge
import com.venusta.app.ui.categoryIcon
import com.venusta.app.ui.entry.AccountLine
import com.venusta.app.ui.entry.AmountHero
import com.venusta.app.ui.entry.ChoicePickerSheet
import com.venusta.app.ui.entry.DateLine
import com.venusta.app.ui.entry.DetailLine
import com.venusta.app.ui.entry.DetailsGroup
import com.venusta.app.ui.entry.EditorHint
import com.venusta.app.ui.entry.EditorLabel
import com.venusta.app.ui.entry.EntryDraft
import com.venusta.app.ui.entry.LineField
import com.venusta.app.ui.entry.OptionLine
import com.venusta.app.ui.entry.TextLine
import com.venusta.app.ui.entry.categoryChoices
import com.venusta.app.ui.entry.cleanAmountInput
import com.venusta.app.ui.theme.VenustaVisuals
import kotlin.math.abs

/** The kinds of record that a scan can save. The others need their own form. */
internal val SAVED_FROM_SCAN = setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME)

/** What was read from the invoice, on the same rows as every other form. */
@Composable
internal fun InvoiceReview(
    draft: EntryDraft,
    analysis: InvoiceAnalysis,
    currencyCode: String,
    categories: List<String>,
    accounts: List<FinancialAccount>,
    account: String,
    onAccount: (String) -> Unit,
    onAnalysis: (InvoiceAnalysis) -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier
) {
    var totalText by draft.remember("review:total") { mutableStateOf(minorInput(analysis.totalMinor)) }
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "total") {
            AmountHero(totalText, {
                totalText = it
                onAnalysis(analysis.copy(totalMinor = InvoiceParser.parseAmountMinor(it)?.coerceAtLeast(0) ?: 0, totalUnconfirmed = false))
            }, currencyCode, isError = analysis.totalMinor <= 0)
            TotalCheck(analysis, currencyCode) { onAnalysis(analysis.copy(totalUnconfirmed = false)) }
        }
        item(key = "details") { InvoiceDetails(draft, analysis, accounts, account, onAccount, onAnalysis) }
        item(key = "items") {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                EditorLabel("Items")
                TextButton(onClick = onRescan) { Text("Scan again") }
            }
            DetailsGroup {
                analysis.lines.forEachIndexed { index, line ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 66.dp), color = VenustaVisuals.accents.glassEdge)
                    key(line.id) {
                        InvoiceItem(draft, line, currencyCode, categories,
                            onChange = { changed -> onAnalysis(analysis.copy(lines = analysis.lines.map { if (it.id == line.id) changed else it })) },
                            onDelete = { onAnalysis(analysis.copy(lines = analysis.lines.filterNot { it.id == line.id })) })
                    }
                }
                if (analysis.lines.size < InvoiceParser.MAX_ITEMS) DetailLine(Icons.Default.Add, "Add an item", divider = analysis.lines.isNotEmpty(), onClick = {
                    onAnalysis(analysis.copy(lines = analysis.lines + InvoiceLineCandidate(
                        description = "Item", amountMinor = (analysis.totalMinor - analysis.allocatedMinor).coerceAtLeast(0),
                        category = categories.firstOrNull { it.equals("Other", true) } ?: categories.first(),
                        confidence = 0f, categoryReason = "Added during review", source = CategorySuggestionSource.USER_REVIEW
                    )))
                }) {}
            }
        }
        if (analysis.warnings.isNotEmpty()) item(key = "warnings") {
            EditorLabel("Please check")
            analysis.warnings.forEach { Text("• $it", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted) }
        }
    }
}

/** Only what still stops the save. A total that is right needs no words. */
@Composable
private fun TotalCheck(analysis: InvoiceAnalysis, currencyCode: String, onConfirm: () -> Unit) {
    val difference = analysis.totalMinor - analysis.allocatedMinor
    when {
        analysis.totalMinor <= 0 -> return
        difference != 0L -> EditorHint("The items are ${money(abs(difference), currencyCode)} ${if (difference > 0) "below" else "above"} the total.", error = true)
        analysis.totalUnconfirmed -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            EditorHint("The total was hard to read.", error = true)
            TextButton(onClick = onConfirm) { Text("The total is right") }
        }
    }
}

@Composable
private fun InvoiceDetails(draft: EntryDraft, analysis: InvoiceAnalysis, accounts: List<FinancialAccount>, account: String, onAccount: (String) -> Unit, onAnalysis: (InvoiceAnalysis) -> Unit) {
    var timeText by draft.remember("review:time") { mutableStateOf(analysis.transactionMinuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty()) }
    DetailsGroup {
        TextLine(Icons.Default.Storefront, "Shop", analysis.merchant, { onAnalysis(analysis.copy(merchant = it.take(100))) }, divider = false)
        DateLine(analysis.date) { onAnalysis(analysis.copy(date = it)) }
        TextLine(Icons.Default.Schedule, "Time", timeText, { value ->
            timeText = value.take(5)
            // An unreadable time is left out rather than silently keeping the old time.
            onAnalysis(analysis.copy(transactionMinuteOfDay = if (value.isBlank()) null else InvoiceDates.parseTimeMinute(value)))
        }, isError = timeText.isNotBlank() && InvoiceDates.parseTimeMinute(timeText) == null)
        AccountLine(if (analysis.suggestedRecordType == ScannedRecordType.INCOME) "Received into" else "Paid from", accounts, account, onSelect = onAccount)
        TextLine(Icons.Default.Payments, "Paid with", analysis.paymentMethod, { onAnalysis(analysis.copy(paymentMethod = it.take(80))) })
        OptionLine(Icons.Default.Category, "Type", ScannedRecordType.entries, analysis.suggestedRecordType, { it.label }) {
            onAnalysis(analysis.copy(suggestedRecordType = it, recordTypeConfidence = 1f, recordTypeReason = "Confirmed during review"))
        }
    }
    if (analysis.suggestedRecordType !in SAVED_FROM_SCAN) EditorHint("A scan saves an expense or income. Use Add for this type.", error = true)
}

/** One item on one row: its category (tap to change), its name and its amount. */
@Composable
private fun InvoiceItem(draft: EntryDraft, line: InvoiceLineCandidate, currencyCode: String, categories: List<String>, onChange: (InvoiceLineCandidate) -> Unit, onDelete: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    var amountText by draft.remember("review:line:${line.id}") { mutableStateOf(minorInput(line.amountMinor)) }
    val name = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        CategoryBadge(categoryIcon(line.category))
        Column(Modifier.weight(1f).padding(start = 14.dp, top = 8.dp, bottom = 4.dp)) {
            BasicTextField(
                line.description, { onChange(line.copy(description = it.take(160), source = CategorySuggestionSource.USER_REVIEW)) },
                Modifier.fillMaxWidth().semantics { contentDescription = "Item" }, textStyle = name, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)
            )
            Text(
                line.suggestedNewCategory?.let { "New: $it" } ?: line.category,
                Modifier.clickable(onClickLabel = "Change category") { choosing = true }.padding(vertical = 6.dp).padding(end = 24.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary
            )
        }
        Box(Modifier.width(84.dp)) {
            LineField("Amount in $currencyCode", amountText, {
                amountText = cleanAmountInput(it)
                onChange(line.copy(amountMinor = InvoiceParser.parseAmountMinor(amountText)?.takeIf { parsed -> parsed > 0 } ?: 0, source = CategorySuggestionSource.USER_REVIEW))
            }, "0.00", isError = line.amountMinor <= 0, keyboardType = KeyboardType.Decimal)
        }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Close, "Remove item", Modifier.size(18.dp), tint = VenustaVisuals.accents.muted) }
    }
    if (choosing) ChoicePickerSheet("Category", remember(categories) { categoryChoices(categories) }, line.category, emptyList(), onDismiss = { choosing = false }) {
        choosing = false
        onChange(line.copy(category = it.id, suggestedNewCategory = null, confidence = 1f, categoryReason = "Confirmed during review", source = CategorySuggestionSource.USER_REVIEW))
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
