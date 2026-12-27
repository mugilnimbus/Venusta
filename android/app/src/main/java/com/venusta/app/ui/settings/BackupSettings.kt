package com.venusta.app.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.FinanceState
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.data.decryptBackup
import com.venusta.app.data.encryptBackup
import com.venusta.app.data.isEncryptedBackup
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.SettingsActionRow
import com.venusta.app.ui.backupFileName
import com.venusta.app.ui.readBackup
import com.venusta.app.ui.saveBackup
import com.venusta.app.ui.shareBackup
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Export as CSV, and encrypted backups. */
@Composable
internal fun BackupSettings(state: FinanceState, viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    var createBackupPassword by remember { mutableStateOf(false) }
    var encryptedBackupToRestore by remember { mutableStateOf<String?>(null) }
    // An encrypted backup waiting for the user to choose where it goes.
    var readyBackup by remember { mutableStateOf<String?>(null) }
    var choosingBackupFile by remember { mutableStateOf(false) }
    val saveBackupFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val encrypted = readyBackup
        choosingBackupFile = false
        // A cancelled save dialog brings back the choice, so the password need not be typed again.
        if (uri != null && encrypted != null) saveBackup(context, uri, encrypted)
            .onSuccess { readyBackup = null; onMessage("Encrypted backup saved") }
            .onFailure { onMessage(it.message ?: "Backup could not be saved") }
    }
    val restoreBackup = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) readBackup(context, uri)
            .onSuccess { raw ->
                if (isEncryptedBackup(raw)) encryptedBackupToRestore = raw
                else viewModel.importJson(raw)
                    .onSuccess { onMessage("Legacy JSON backup restored. Save a new encrypted backup when convenient.") }
                    .onFailure { onMessage(it.message ?: "That backup could not be read") }
            }
            .onFailure { onMessage(it.message ?: "That backup could not be read") }
    }
    SectionTitle("Export and backup", icon = Icons.Default.Backup, description = "Portable copies you control")
    AppCard(Modifier.fillMaxWidth()) {
        SettingsAction(Icons.Default.TableView, "Export transactions", "Share a CSV copy of your personal transactions") {
            shareText(context, "Venusta transactions", transactionsCsv(state), "text/csv")
        }
        HorizontalDivider()
        SettingsAction(Icons.Default.Backup, "Save encrypted backup", "Choose a password, then save or share a portable .venustabackup file") { createBackupPassword = true }
        HorizontalDivider()
        SettingsAction(Icons.Default.Restore, "Restore a backup file", "Choose an encrypted .venustabackup or older .nimbusbackup file, or an older JSON backup") { restoreBackup.launch("*/*") }
    }

    if (createBackupPassword) BackupPasswordDialog(
        title = "Protect this backup", confirmLabel = "Save backup", requireConfirmation = true,
        onDismiss = { createBackupPassword = false }
    ) { password ->
        runCatching { encryptBackup(viewModel.exportJson(), password) }
            .onSuccess { encrypted -> readyBackup = encrypted }
            .onFailure { onMessage(it.message ?: "Backup could not be saved") }
        createBackupPassword = false
    }
    if (readyBackup != null && !choosingBackupFile) AlertDialog(
        onDismissRequest = { readyBackup = null },
        title = { Text("Backup ready") },
        text = { Text("Save the encrypted file on this phone, or share it to OneDrive, Google Drive or another app.", color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = { TextButton(onClick = { choosingBackupFile = true; saveBackupFile.launch(backupFileName()) }) { Text("Save to phone") } },
        dismissButton = { TextButton(onClick = {
            readyBackup?.let { shareBackup(context, it).onFailure { error -> onMessage(error.message ?: "Backup could not be shared") } }
            readyBackup = null
        }) { Text("Share") } }
    )
    encryptedBackupToRestore?.let { encrypted -> BackupPasswordDialog(
        title = "Unlock backup", confirmLabel = "Restore", requireConfirmation = false,
        onDismiss = { encryptedBackupToRestore = null }
    ) { password ->
        runCatching { decryptBackup(encrypted, password) }
            .onSuccess { raw -> viewModel.importJson(raw)
                .onSuccess { onMessage("Backup restored"); encryptedBackupToRestore = null }
                .onFailure { onMessage("This backup contains unsupported or damaged data") }
            }
            .onFailure { onMessage("Wrong password or damaged backup") }
    } }
}

@Composable
private fun SettingsAction(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, action: () -> Unit) {
    SettingsActionRow(title, subtitle, icon, action)
}

private fun shareText(context: android.content.Context, subject: String, body: String, type: String) {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        this.type = type
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }, "Share"))
}

private fun transactionsCsv(state: FinanceState): String = buildString {
    appendLine("date,time,parent_transaction_id,line_item,type,category,account,amount,currency,payment_method,note")
    state.transactions.sortedByDescending { it.epochDay }.forEach { item ->
        val allocations = item.lineItems.takeIf { it.isNotEmpty() && it.sumOf { line -> line.amountMinor } == item.amountMinor }
            ?: listOf(TransactionLineItem("", "", item.amountMinor, item.category))
        allocations.forEach { line ->
            val amount = (if (item.type == TransactionType.INCOME) line.amountMinor else -line.amountMinor) / 100.0
            appendLine(listOf(
                LocalDate.ofEpochDay(item.epochDay).format(DateTimeFormatter.ISO_DATE),
                item.minuteOfDay?.let { "%02d:%02d".format(it / 60, it % 60) }.orEmpty(), item.id, line.description,
                item.type.name.lowercase(), line.category, state.accountName(item.account),
                "%.2f".format(java.util.Locale.ROOT, amount), referenceCurrency(state, item.account), item.paymentMethod, item.note
            ).joinToString(",") { csvCell(it) })
        }
    }
}

private fun csvCell(value: String): String = "\"${value.replace("\"", "\"\"")}\""


@Composable
private fun BackupPasswordDialog(
    title: String,
    confirmLabel: String,
    requireConfirmation: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val minimumLength = if (requireConfirmation) 12 else 1
    val strength = listOf(
        password.any(Char::isLowerCase),
        password.any(Char::isUpperCase),
        password.any(Char::isDigit),
        password.any { !it.isLetterOrDigit() }
    ).count { it } + if (password.length >= 16) 1 else 0
    val valid = password.length >= minimumLength && (!requireConfirmation || (password == confirmation && strength >= 3))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Venusta cannot recover this backup password. Store it separately.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(password, { password = it }, label = { Text("Backup password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            if (requireConfirmation) Text(
                "Strength: ${when { password.length < 12 -> "too short"; strength >= 5 -> "strong"; strength >= 3 -> "good"; else -> "weak" }} · use 12+ characters and at least three character types",
                style = MaterialTheme.typography.bodySmall,
                color = if (valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (requireConfirmation) OutlinedTextField(confirmation, { confirmation = it }, label = { Text("Confirm password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, isError = confirmation.isNotEmpty() && confirmation != password)
        } },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(password) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
