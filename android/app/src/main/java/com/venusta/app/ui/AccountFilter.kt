package com.venusta.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinancialAccount
import com.venusta.app.ui.theme.VenustaVisuals

/** The button of the account filter in Activity and Reports. Nothing in [chosen] means every account. */
@Composable
internal fun AccountFilterButton(accounts: List<FinancialAccount>, chosen: Set<String>, onChoose: (Set<String>) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) { Text("Accounts: ${accountFilterLabel(accounts, chosen)}") }
    if (choosing) AccountFilterDialog(accounts, chosen, { choosing = false }) { onChoose(it); choosing = false }
}

internal fun accountFilterLabel(accounts: List<FinancialAccount>, chosen: Set<String>): String {
    val names = accounts.filter { it.id in chosen }.map { it.name }
    return when (names.size) {
        0 -> "All accounts"
        1, 2 -> names.joinToString()
        else -> "${names.size} accounts"
    }
}

@Composable
private fun AccountFilterDialog(accounts: List<FinancialAccount>, chosen: Set<String>, onDismiss: () -> Unit, onApply: (Set<String>) -> Unit) {
    var picked by remember { mutableStateOf(chosen) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose accounts") },
        text = {
            LazyColumn(Modifier.heightIn(max = 430.dp)) {
                items(accounts.sortedByDescending { it.active }, key = { it.id }) { account ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(account.id in picked, role = Role.Checkbox) { on ->
                            picked = if (on) picked + account.id else picked - account.id
                        },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(account.id in picked, onCheckedChange = null)
                        Text(account.name, Modifier.weight(1f).padding(start = 12.dp))
                        if (!account.active) Text("Archived", style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = picked.isNotEmpty(), onClick = { onApply(picked) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = { onApply(emptySet()) }) { Text("All accounts") } }
    )
}
