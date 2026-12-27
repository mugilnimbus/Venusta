package com.venusta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.ledger.RecordChange
import com.venusta.app.ledger.accountCurrency
import com.venusta.app.ledger.accountStatement
import com.venusta.app.ledger.balanceCheckResult
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ledger.parseRate
import com.venusta.app.ui.entry.DateSelector
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private val dayFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy")

/**
 * One account: its monthly statement (Issue #34), its balance checks (M-09) and its tracking start (M-06).
 * Opened from the account list in Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountLedgerSheet(state: FinanceState, account: FinancialAccount, viewModel: FinanceViewModel, onDismiss: () -> Unit) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    var addingCheck by remember { mutableStateOf(false) }
    var movingStart by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val code = accountCurrency(state, account)
    val statement = remember(state, month) { accountStatement(state, account.id, month) }
    val checks = remember(state) { state.balanceChecks.filter { it.accountId == account.id }.sortedByDescending { it.epochDay }.map { balanceCheckResult(state, it) } }
    val locked = state.monthLocks.any { it.month == month.toString() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(account.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "Holds $code" + (account.openingEpochDay?.let { " • tracked from ${LocalDate.ofEpochDay(it).format(dayFormat)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            // ---------------------------------------------------------------- statement
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous month") }
                    Text(month.format(monthFormat), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { if (locked) viewModel.edits.accounts.unlockMonth(month) else viewModel.edits.accounts.lockMonth(month) }) {
                        Icon(if (locked) Icons.Default.Lock else Icons.Default.LockOpen, if (locked) "Unlock ${month.format(monthFormat)}" else "Lock ${month.format(monthFormat)}")
                    }
                    IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next month") }
                }
                if (locked) Text("This month is locked: its entries cannot be added, changed or deleted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (statement == null) {
                item { Text("No statement: this account does not exist any more.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                item { StatementRow("Balance before", money(statement.openingMinor, code), bold = true) }
                if (statement.lines.isEmpty()) item { Text("No entries this month.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                items(statement.lines) { line ->
                    StatementRow("${LocalDate.ofEpochDay(line.epochDay).format(dayFormat)} • ${line.description}", (if (line.changeMinor > 0) "+" else "") + money(line.changeMinor, code))
                }
                item { HorizontalDivider(); StatementRow("Balance after", money(statement.closingMinor, code), bold = true) }
            }
            // ---------------------------------------------------------------- balance checks
            item {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Balance checks", style = MaterialTheme.typography.titleMedium)
                        Text("Compare with a bank or lender statement. A check never changes a balance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { addingCheck = true }) { Text("Add") }
                }
            }
            items(checks, key = { it.check.id }) { result ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${LocalDate.ofEpochDay(result.check.epochDay).format(dayFormat)}: statement ${money(result.check.statedMinor, code)}")
                        Text(
                            if (result.agrees) "Agrees with the app"
                            else "App shows ${money(result.appMinor, code)} • difference ${money(result.differenceMinor, code)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (result.agrees) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        if (!result.agrees) TextButton(onClick = {
                            notice = if (viewModel.edits.accounts.setOpeningFromCheck(result.check)) null
                            else "The opening cannot take this difference. Record the missing entry instead."
                        }) { Text("Set opening from this check") }
                    }
                    IconButton(onClick = { viewModel.edits.accounts.deleteBalanceCheck(result.check.id) }) { Icon(Icons.Default.Delete, "Delete check") }
                }
            }
            // ---------------------------------------------------------------- tracking start
            item {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { movingStart = true }, enabled = account.openingEpochDay != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Add older history: start tracking earlier")
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (addingCheck) BalanceCheckDialog(code, onDismiss = { addingCheck = false }) { date, stated ->
        viewModel.edits.accounts.saveBalanceCheck(null, account.id, date, stated)
        addingCheck = false
    }
    if (movingStart) {
        var date by remember { mutableStateOf(account.openingEpochDay?.let { LocalDate.ofEpochDay(it).minusMonths(1) } ?: LocalDate.now()) }
        AlertDialog(
            onDismissRequest = { movingStart = false },
            title = { Text("Start tracking earlier") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The balance on the current start is kept as a balance check. Enter the older entries, then use \"Set opening from this check\" so today's balance stays the same.", style = MaterialTheme.typography.bodySmall)
                    DateSelector("New tracking start", date, { date = it })
                }
            },
            confirmButton = { TextButton(onClick = {
                notice = if (viewModel.edits.accounts.moveTrackingStart(account.id, date)) null else "Choose a date before the current tracking start."
                movingStart = false
            }) { Text("Move start") } },
            dismissButton = { TextButton(onClick = { movingStart = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StatementRow(label: String, value: String, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), fontWeight = if (bold) FontWeight.SemiBold else null, style = MaterialTheme.typography.bodyMedium)
        Text(value, fontWeight = if (bold) FontWeight.SemiBold else null, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BalanceCheckDialog(currencyCode: String, onDismiss: () -> Unit, onSave: (LocalDate, Long) -> Unit) {
    var date by remember { mutableStateOf(LocalDate.now()) }
    var amount by remember { mutableStateOf("") }
    val minor = parseMinor(amount.trim().removePrefix("-"))?.let { if (amount.trim().startsWith("-")) -it else it }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add balance check") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DateSelector("Statement date", date, { date = it })
                OutlinedTextField(
                    amount, { amount = it }, label = { Text("Statement balance ($currencyCode)") },
                    supportingText = { Text("What the account holds, or for a card or loan, what is owed") },
                    isError = amount.isNotBlank() && minor == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(enabled = minor != null, onClick = { onSave(date, minor!!) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Locked months (M-14) and entered exchange rates, for the Accounts page of Settings. */
@Composable
internal fun LedgerSettingsCard(state: FinanceState, viewModel: FinanceViewModel) {
    var addingRate by remember { mutableStateOf(false) }
    AppCard(Modifier.fillMaxWidth()) {
        Text("Locked months", style = MaterialTheme.typography.titleSmall)
        Text("Lock a month after you check it against your statements. Open an account to lock or unlock a month.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.monthLocks.isEmpty()) Text("No month is locked.", style = MaterialTheme.typography.bodySmall)
        state.monthLocks.sortedByDescending { it.month }.forEach { lock ->
            val month = runCatching { YearMonth.parse(lock.month) }.getOrNull() ?: return@forEach
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, null)
                Text(month.format(monthFormat), Modifier.weight(1f).padding(start = 8.dp))
                TextButton(onClick = { viewModel.edits.accounts.unlockMonth(month) }) { Text("Unlock") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Exchange rates", style = MaterialTheme.typography.titleSmall)
                Text("Used for totals in ${state.currencyCode}. Transfers between currencies add their own rate.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { addingRate = true }) { Text("Add") }
        }
        state.exchangeRates.sortedByDescending { it.epochDay }.forEach { rate ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${LocalDate.ofEpochDay(rate.epochDay).format(dayFormat)}: 1 ${rate.base} = ${rate.rate} ${rate.quote}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                IconButton(onClick = { viewModel.edits.accounts.deleteExchangeRate(rate.id) }) { Icon(Icons.Default.Delete, "Delete rate") }
            }
        }
    }
    if (addingRate) {
        var date by remember { mutableStateOf(LocalDate.now()) }
        var base by remember { mutableStateOf("") }
        var quote by remember { mutableStateOf(state.currencyCode) }
        var rate by remember { mutableStateOf("") }
        val valid = base.trim().length == 3 && quote.trim().length == 3 && !base.trim().equals(quote.trim(), true) && parseRate(rate) != null
        AlertDialog(
            onDismissRequest = { addingRate = false },
            title = { Text("Add exchange rate") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DateSelector("Rate date", date, { date = it })
                    OutlinedTextField(base, { base = it.take(3).uppercase() }, label = { Text("From currency, e.g. USD") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(quote, { quote = it.take(3).uppercase() }, label = { Text("To currency") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        rate, { rate = it }, label = { Text("Rate: 1 ${base.ifBlank { "…" }} = ? ${quote.ifBlank { "…" }}") },
                        isError = rate.isNotBlank() && parseRate(rate) == null, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = { TextButton(enabled = valid, onClick = { if (viewModel.edits.accounts.saveExchangeRate(date, base, quote, rate)) addingRate = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { addingRate = false }) { Text("Cancel") } }
        )
    }
}

/** Earlier versions of one record (M-08), newest first. Empty when it was never changed. */
@Composable
internal fun RecordHistoryList(versions: List<Pair<Long, RecordChange>>) {
    if (versions.isEmpty()) return
    val format = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Earlier versions", style = MaterialTheme.typography.titleSmall)
        versions.forEach { (at, change) ->
            val time = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).format(format)
            Text("Changed $time", style = MaterialTheme.typography.labelMedium)
            Text(historySummary(change.before), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A short, readable form of a record's earlier JSON: its amount, date and text fields. */
private fun historySummary(raw: String?): String {
    val obj = raw?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() } ?: return "Not available"
    fun field(name: String) = (obj[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
    return listOfNotNull(
        field("amountMinor")?.toLongOrNull()?.let { "amount ${minorInput(it)}" },
        field("epochDay")?.toLongOrNull()?.let { "on ${LocalDate.ofEpochDay(it).format(dayFormat)}" },
        field("category")?.let { "category $it" },
        field("title") ?: field("name"),
        field("note")?.takeIf { it.isNotBlank() }?.let { "note: $it" }
    ).joinToString(" • ").ifBlank { "Earlier version kept" }
}
