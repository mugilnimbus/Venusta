package com.venusta.app.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.BuildConfig
import com.venusta.app.FinanceViewModel
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle

/** The version, and erasing everything on this phone. */
@Composable
internal fun AboutPage(viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    var resetDialog by remember { mutableStateOf(false) }
    SectionTitle("About", icon = Icons.Default.Info, description = "Build information and local reset")
    AppCard(Modifier.fillMaxWidth()) {
        Text("Venusta", fontWeight = FontWeight.Bold)
        Text("Private build ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { resetDialog = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Icon(Icons.Default.DeleteForever, null); Spacer(Modifier.width(8.dp)); Text("Erase all app data")
        }
    }

    if (resetDialog) {
        AlertDialog(
            onDismissRequest = { resetDialog = false },
            title = { Text("Erase everything?") },
            text = { Text("All transactions, budgets, groups, and settings will be removed from this phone. Copy a backup first if you may need them later.") },
            confirmButton = { TextButton(onClick = { resetDialog = false; viewModel.reset { onMessage("All app data erased") } }) { Text("Erase") } },
            dismissButton = { TextButton(onClick = { resetDialog = false }) { Text("Cancel") } }
        )
    }
}
