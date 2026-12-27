package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.expenseCategories
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate

data class ScheduledPaymentDraft(
    val title: String,
    val amountMinor: Long,
    val category: String,
    val account: String,
    val startDate: LocalDate,
    val intervalCount: Int,
    val intervalUnit: ScheduleIntervalUnit,
    val reminderDaysBefore: Int,
    val note: String,
    val active: Boolean
)

private enum class SchedulePreset(val label: String) { MONTHLY("Monthly"), QUARTERLY("Quarterly"), YEARLY("Yearly"), CUSTOM("Custom") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledPaymentEditorSheet(
    homeCurrency: String,
    customExpenseCategories: List<String>,
    accounts: List<FinancialAccount>,
    existing: ScheduledPayment? = null,
    onDismiss: () -> Unit,
    onSave: (ScheduledPaymentDraft) -> Unit
) {
    val draft = rememberEntryDraft("schedule", existing?.id)
    var title by draft.remember("title") { mutableStateOf(existing?.title.orEmpty()) }
    var amount by draft.remember("amount") { mutableStateOf(existing?.let { minorInput(it.amountMinor) }.orEmpty()) }
    var category by draft.remember("category") { mutableStateOf(existing?.category ?: expenseCategories.first()) }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    var startDate by draft.remember("startDate") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.startEpochDay) } ?: LocalDate.now().plusMonths(1)) }
    val initialPreset = when {
        existing == null || (existing.intervalCount == 1 && existing.intervalUnit == ScheduleIntervalUnit.MONTHS) -> SchedulePreset.MONTHLY
        existing.intervalCount == 3 && existing.intervalUnit == ScheduleIntervalUnit.MONTHS -> SchedulePreset.QUARTERLY
        existing.intervalCount == 1 && existing.intervalUnit == ScheduleIntervalUnit.YEARS -> SchedulePreset.YEARLY
        else -> SchedulePreset.CUSTOM
    }
    var preset by draft.remember("preset") { mutableStateOf(initialPreset) }
    var intervalCount by draft.remember("intervalCount") { mutableStateOf(existing?.intervalCount?.toString() ?: "1") }
    var intervalUnit by draft.remember("intervalUnit") { mutableStateOf(existing?.intervalUnit ?: ScheduleIntervalUnit.MONTHS) }
    var reminderDays by draft.remember("reminderDays") { mutableIntStateOf(existing?.reminderDaysBefore ?: 1) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    var active by draft.remember("active") { mutableStateOf(existing?.active ?: true) }
    val currencyCode = accounts.currencyOf(account, homeCurrency)
    val categories = (expenseCategories + customExpenseCategories).distinct()
    val parsedAmount = parseMinor(amount)
    val customCount = intervalCount.toIntOrNull()
    val resolvedInterval = when (preset) {
        SchedulePreset.MONTHLY -> 1 to ScheduleIntervalUnit.MONTHS
        SchedulePreset.QUARTERLY -> 3 to ScheduleIntervalUnit.MONTHS
        SchedulePreset.YEARLY -> 1 to ScheduleIntervalUnit.YEARS
        SchedulePreset.CUSTOM -> (customCount ?: 0) to intervalUnit
    }
    val valid = title.isNotBlank() && parsedAmount?.let { it > 0 } == true && resolvedInterval.first in 1..10_000

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "New scheduled payment" else "Edit scheduled payment",
            actionLabel = if (existing == null) parsedAmount?.takeIf { it > 0 }?.let { "Schedule ${money(it, currencyCode)}" } ?: "Save schedule" else "Save changes",
            actionEnabled = valid,
            onAction = { onSave(ScheduledPaymentDraft(title, parsedAmount!!, category, account, startDate, resolvedInterval.first, resolvedInterval.second, reminderDays, note, active)) }
        ) {
            AmountHero(amount, { amount = it }, currencyCode, isError = amount.isNotBlank() && parsedAmount?.let { it > 0 } != true, focusOnOpen = existing == null && amount.isBlank())
            EditorHint("A reminder only. It counts as spending when you mark it paid.")
            DetailsGroup {
                TextLine(Icons.Default.Label, "Name", title, { title = it.take(160) }, placeholder = "Internet bill", divider = false)
                CategoryLine(categories, category) { category = it }
                AccountLine("Paid from", accounts, account) { account = it }
            }
            DetailsGroup {
                OptionLine(Icons.Default.Repeat, "Repeats", SchedulePreset.entries, preset, { it.label }, divider = false) { preset = it }
                if (preset == SchedulePreset.CUSTOM) {
                    DetailLine(Icons.Default.Tune, "Every") {
                        Box(Modifier.width(56.dp)) {
                            LineField("Repeat every", intervalCount, { intervalCount = it.filter(Char::isDigit).take(5) }, "1", isError = customCount == null || customCount < 1, keyboardType = KeyboardType.Number)
                        }
                        var unitOpen by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { unitOpen = true }) { Text(intervalUnit.label) }
                            DropdownMenu(unitOpen, { unitOpen = false }) {
                                ScheduleIntervalUnit.entries.forEach { unit -> DropdownMenuItem(text = { Text(unit.label) }, onClick = { intervalUnit = unit; unitOpen = false }) }
                            }
                        }
                    }
                }
                DateLine(startDate, "First due") { startDate = it }
                OptionLine(Icons.Default.NotificationsActive, "Remind me", listOf(1, 3), reminderDays, { if (it == 1) "1 day before" else "$it days before" }) { reminderDays = it }
                NoteLine(note, { note = it })
                if (existing != null) SwitchLine(Icons.Default.PauseCircle, if (active) "Reminders on" else "Paused", active, { active = it })
            }
        }
    }
}
