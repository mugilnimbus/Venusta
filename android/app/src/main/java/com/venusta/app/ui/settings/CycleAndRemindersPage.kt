package com.venusta.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.venusta.app.FinanceViewModel
import com.venusta.app.PaymentReminderScheduler
import com.venusta.app.data.FinanceState
import com.venusta.app.ledger.monthlyCycle
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.SectionTitle
import java.time.format.DateTimeFormatter

/** The day the monthly totals start again, and payment reminders. */
@Composable
internal fun CycleAndRemindersPage(state: FinanceState, viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    var monthStartDay by remember(state.monthStartDay) { mutableStateOf(state.monthStartDay.toString()) }
    var notificationsAllowed by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = granted
        if (granted) PaymentReminderScheduler.schedule(context)
    }
    SectionTitle("Monthly cycle & reminders", icon = Icons.Default.NotificationsActive, description = "Control resets and upcoming-payment alerts")
    AppCard(Modifier.fillMaxWidth()) {
        val cycle = monthlyCycle(LocalToday.current, state.monthStartDay)
        Text("Monthly totals reset day", fontWeight = FontWeight.Bold)
        Text(
            "Spent and budgets currently cover ${cycle.start.format(DateTimeFormatter.ofPattern("d MMM yyyy"))} to ${cycle.endInclusive.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}. Income remains your all-time earned total.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                monthStartDay, { monthStartDay = it.filter(Char::isDigit).take(2) },
                label = { Text("Start day (1–31)") }, singleLine = true, modifier = Modifier.weight(1f)
            )
            Button(enabled = monthStartDay.toIntOrNull() in 1..31, onClick = {
                viewModel.edits.preferences.updateMonthStartDay(monthStartDay.toInt())
                onMessage("Monthly cycle updated")
            }) { Text("Save") }
        }
        Text("For short months, day 29–31 uses that month's final day.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp)); HorizontalDivider(); Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (notificationsAllowed) Icons.Default.NotificationsActive else Icons.Default.NotificationsOff, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Payment reminders", fontWeight = FontWeight.Bold)
                Text(if (notificationsAllowed) "Enabled for loan and scheduled-payment due dates" else "Permission is needed before Venusta can alert you", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (!notificationsAllowed && Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(10.dp))
            Button(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) { Text("Enable reminders") }
        }
    }
}
