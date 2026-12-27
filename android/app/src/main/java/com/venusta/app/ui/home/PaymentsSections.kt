package com.venusta.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.accountName
import com.venusta.app.ledger.UpcomingPaymentKind
import com.venusta.app.ledger.money
import com.venusta.app.ledger.nextScheduledDue
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.EmptyState
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.entry.DateSelector
import com.venusta.app.ui.theme.ExpenseRed
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Every payment that is due soon. */
@Composable
internal fun UpcomingPaymentsCard(state: FinanceState, numbers: HomeNumbers, onRecordLoanPayment: (Loan) -> Unit, onPaySchedule: (ScheduledPayment) -> Unit, onAddScheduledPayment: () -> Unit) {
    val now = LocalToday.current
    SectionTitle("Upcoming payments", icon = Icons.Default.EventRepeat, description = "Loans, subscriptions, and scheduled obligations")
    Spacer(Modifier.height(16.dp))
    AppCard(Modifier.fillMaxWidth()) {
        numbers.byCurrency.filter { it.tomorrowOutgoing > 0L && it.tomorrowOutgoing > it.figures.available }.forEach { own ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.WarningAmber, null, tint = ExpenseRed)
                Spacer(Modifier.width(8.dp))
                Text("Tomorrow's ${money(-own.tomorrowOutgoing, own.currency, signed = true)} payments exceed your available ${money(own.figures.available, own.currency, signed = true)}.", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp)); HorizontalDivider()
        }
        if (numbers.upcoming.isEmpty()) {
            Text("No upcoming payments in your visible Home sections.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.homePanels.showSubscriptions) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onAddScheduledPayment, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.EventRepeat, null); Spacer(Modifier.width(6.dp)); Text("Add scheduled payment") }
            }
        } else {
            numbers.upcoming.forEach { payment ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(payment.title, fontWeight = FontWeight.SemiBold)
                        val dueText = when {
                            payment.dueDate.isBefore(now) -> "Overdue • ${payment.dueDate.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}"
                            payment.dueDate == now -> "Due today"
                            payment.dueDate == now.plusDays(1) -> "Due tomorrow"
                            else -> "Due ${payment.dueDate.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}"
                        }
                        Text("$dueText • ${state.accountName(payment.account)}", style = MaterialTheme.typography.bodySmall, color = if (payment.dueDate.isBefore(now)) ExpenseRed else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(money(if (payment.incoming) payment.amountMinor else -payment.amountMinor, payment.currencyCode, signed = true), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    IconButton(onClick = {
                        if (payment.kind == UpcomingPaymentKind.LOAN) state.loans.firstOrNull { it.id == payment.referenceId }?.let(onRecordLoanPayment)
                        else state.scheduledPayments.firstOrNull { it.id == payment.referenceId }?.let(onPaySchedule)
                    }) { Icon(if (payment.kind == UpcomingPaymentKind.LOAN) Icons.Default.Payments else Icons.Default.CheckCircle, if (payment.incoming) "Record received" else "Mark paid") }
                }
            }
        }
    }
}

@Composable
internal fun SchedulesCard(state: FinanceState, onAddScheduledPayment: () -> Unit, onEditScheduledPayment: (ScheduledPayment) -> Unit, onDeleteScheduledPayment: (String) -> Unit) {
    var deletingSchedule by remember { mutableStateOf<ScheduledPayment?>(null) }
    SectionTitle("Subscriptions & scheduled payments", "Add", { onAddScheduledPayment() }, Icons.Default.EventRepeat, "Repeating payments and reminder plans")
    Spacer(Modifier.height(16.dp))
    AppCard(Modifier.fillMaxWidth()) {
        if (state.scheduledPayments.isEmpty()) {
            EmptyState("No scheduled payments", "Add subscriptions or any repeating payment and choose when Venusta should remind you.", "Add schedule", onAddScheduledPayment)
        } else state.scheduledPayments.sortedBy { it.title.lowercase() }.forEach { payment ->
            val due = nextScheduledDue(payment)
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.EventRepeat, null, tint = if (payment.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(payment.title, fontWeight = FontWeight.SemiBold)
                    Text("${money(payment.amountMinor, referenceCurrency(state, payment.account))} • ${if (payment.intervalCount == 1) "Every ${payment.intervalUnit.label.dropLastWhile { it == 's' }.lowercase()}" else "Every ${payment.intervalCount} ${payment.intervalUnit.label.lowercase()}"}${due?.let { " • next ${it.format(DateTimeFormatter.ofPattern("d MMM"))}" }.orEmpty()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { onEditScheduledPayment(payment) }) { Icon(Icons.Default.Edit, "Edit schedule") }
                IconButton(onClick = { deletingSchedule = payment }) { Icon(Icons.Default.DeleteOutline, "Delete schedule") }
            }
        }
    }
    deletingSchedule?.let { payment ->
        AlertDialog(
            onDismissRequest = { deletingSchedule = null },
            title = { Text("Delete ${payment.title} schedule?") },
            text = { Text("Previously recorded expenses are kept. Only future reminders are removed.") },
            confirmButton = { TextButton(onClick = { onDeleteScheduledPayment(payment.id); deletingSchedule = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletingSchedule = null }) { Text("Cancel") } }
        )
    }
}

/** Asks for the real payment date before a scheduled payment is recorded. */
@Composable
internal fun PayScheduleDialog(payment: ScheduledPayment, state: FinanceState, onDismiss: () -> Unit, onPaid: (LocalDate) -> Unit) {
    var paidDate by remember(payment.id) { mutableStateOf(LocalDate.now()) }
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text("Mark ${payment.title} as paid?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("This creates a ${money(payment.amountMinor, referenceCurrency(state, payment.account))} expense in ${payment.category} from ${state.accountName(payment.account)}. You can undo it immediately, and deleting the activity later reopens this due payment.")
            DateSelector("Actual payment date", paidDate, { paidDate = it })
        } },
        confirmButton = { TextButton(onClick = { onPaid(paidDate) }) { Text("Mark paid") } },
        dismissButton = { TextButton(onClick = { onDismiss() }) { Text("Cancel") } }
    )
}
