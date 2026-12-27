package com.venusta.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.decryptBackup
import com.venusta.app.data.isEncryptedBackup
import kotlinx.coroutines.launch

/** Shown instead of the app when the encrypted ledger cannot be read. */
@Composable
internal fun LocalDataRecoveryScreen(viewModel: FinanceViewModel, error: String) {
    val context = LocalContext.current
    var encryptedBackup by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmErase by remember { mutableStateOf(false) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) readBackup(context, uri).onSuccess { raw ->
            if (isEncryptedBackup(raw)) encryptedBackup = raw
            else viewModel.importJson(raw).onFailure { message = "That legacy backup could not be read" }
        }.onFailure { message = it.message ?: "Backup could not be opened" }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(28.dp).navigationBarsPadding(), verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.HealthAndSafety, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(54.dp))
            Spacer(Modifier.height(18.dp))
            Text("Your local ledger needs recovery", style = MaterialTheme.typography.headlineMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text("Venusta could not safely read the encrypted local database. It locked the ledger instead of replacing it with an empty account.")
            Spacer(Modifier.height(12.dp))
            Text("Do not clear app storage if this phone contains your only copy. Recover from your private server or an encrypted .venustabackup file, or preserve the phone data for support.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(20.dp))
            Button(onClick = { restore.launch("*/*") }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Restore, null); Spacer(Modifier.width(8.dp)); Text("Restore a backup") }
            TextButton(onClick = { confirmErase = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Erase unreadable local copy") }
        }
    }
    encryptedBackup?.let { encrypted -> AlertDialog(
        onDismissRequest = { encryptedBackup = null; password = "" },
        title = { Text("Unlock backup") },
        text = { OutlinedTextField(password, { password = it }, label = { Text("Backup password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true) },
        confirmButton = { TextButton(enabled = password.length >= 8, onClick = {
            runCatching { decryptBackup(encrypted, password) }.onSuccess { raw ->
                viewModel.importJson(raw).onSuccess { encryptedBackup = null; password = "" }.onFailure { message = "Backup data is unsupported or damaged" }
            }.onFailure { message = "Wrong password or damaged backup" }
        }) { Text("Restore") } },
        dismissButton = { TextButton(onClick = { encryptedBackup = null; password = "" }) { Text("Cancel") } }
    ) }
    if (confirmErase) {
        var confirmation by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            title = { Text("Erase unreadable local copy?") },
            text = { Column { Text("Only do this after confirming the private server or a backup contains your data. Type ERASE to continue."); OutlinedTextField(confirmation, { confirmation = it }, label = { Text("ERASE") }, singleLine = true) } },
            confirmButton = { TextButton(enabled = confirmation == "ERASE", onClick = { viewModel.reset(); confirmErase = false }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Erase") } },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } }
        )
    }
    message?.let { AlertDialog(onDismissRequest = { message = null }, title = { Text(it) }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } }) }
}
