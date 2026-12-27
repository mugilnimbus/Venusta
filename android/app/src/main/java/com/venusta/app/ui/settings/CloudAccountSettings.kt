package com.venusta.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.InviteResponse
import com.venusta.app.data.SyncPhase
import com.venusta.app.data.accountName
import com.venusta.app.sync.enrollmentDeepLink
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.VenustaQrCode

/** The private server account: sign in, sync, invitations, other group servers, and deletion. */
@Composable
internal fun CloudAccountSettings(viewModel: FinanceViewModel, connect: CloudConnectState, onScanQr: () -> Unit, onMessage: (String) -> Unit) {
    val sync by viewModel.syncState.collectAsStateWithLifecycle()
    var accountInvite by remember { mutableStateOf<InviteResponse?>(null) }
    var accountInviteBusy by remember { mutableStateOf(false) }
    var accountDeletionPermanent by remember { mutableStateOf<Boolean?>(null) }
    var accountDeletionBusy by remember { mutableStateOf(false) }
    SectionTitle("Private cloud sync", icon = Icons.Default.CloudSync, description = "Your self-hosted encrypted account connection")
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (sync.phase) {
                    SyncPhase.UP_TO_DATE -> Icons.Default.CloudDone
                    SyncPhase.SYNCING -> Icons.Default.Sync
                    SyncPhase.SIGNED_OUT -> Icons.Default.CloudOff
                    else -> Icons.Default.CloudQueue
                }, null, tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(sync.accountName ?: "Not signed in", fontWeight = FontWeight.Bold)
                sync.accountUsername?.let { Text("@$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                Text(sync.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sync.pendingCount > 0) Text("${sync.pendingCount} change(s) safely waiting on this phone", style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (sync.phase == SyncPhase.SIGNED_OUT) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = {
                    connect.openSignIn(create = false)
                }, modifier = Modifier.weight(1f)) { Text("Sign in") }
                OutlinedButton(onClick = {
                    connect.openSignIn(create = true)
                }, modifier = Modifier.weight(1f)) { Text("Create account") }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onScanQr, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Scan Venusta QR") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(enabled = sync.phase != SyncPhase.SYNCING, onClick = {
                    viewModel.syncNow { it.onFailure { error -> onMessage(error.message ?: "Sync failed") } }
                }, modifier = Modifier.weight(1f)) { Text("Sync now") }
                OutlinedButton(onClick = { connect.joinCode = "" }, modifier = Modifier.weight(1f)) { Text("Join group") }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onScanQr, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Scan group QR") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = !accountInviteBusy,
                onClick = {
                    accountInviteBusy = true
                    viewModel.createAccountInvite { result ->
                        accountInviteBusy = false
                        result.onSuccess { accountInvite = it }.onFailure { onMessage(it.message ?: "Could not create invitation") }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Icon(Icons.Default.PersonAdd, null); Spacer(Modifier.width(8.dp)); Text(if (accountInviteBusy) "Creating…" else "Invite a new user") }
            TextButton(onClick = viewModel::logout, modifier = Modifier.align(Alignment.End)) { Text("Sign out") }
        }
    }
    GroupServersCard(viewModel, onMessage)
    if (sync.phase != SyncPhase.SIGNED_OUT) {
        SectionTitle("Account and data", icon = Icons.Default.ManageAccounts, description = "Cloud-account lifecycle and retention")
        AppCard(Modifier.fillMaxWidth()) {
            Text("Delete your cloud account", fontWeight = FontWeight.Bold)
            Text("Trash signs out every phone and retains your server data for 90 days. Permanent deletion removes your account and personal records immediately; joint group history is anonymized for the other members.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { accountDeletionPermanent = false }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DeleteOutline, null); Spacer(Modifier.width(8.dp)); Text("Move account to Trash")
            }
            TextButton(onClick = { accountDeletionPermanent = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), modifier = Modifier.align(Alignment.End)) {
                Text("Delete permanently now")
            }
        }
    }

    accountInvite?.let { invite ->
        AccountInviteQrDialog(viewModel.serverUrl(), invite.code, onDismiss = { accountInvite = null })
    }

    accountDeletionPermanent?.let { permanent ->
        DeleteCloudAccountDialog(
            username = sync.accountUsername.orEmpty(),
            permanent = permanent,
            busy = accountDeletionBusy,
            onDismiss = { if (!accountDeletionBusy) accountDeletionPermanent = null },
            onDelete = { username, password ->
                accountDeletionBusy = true
                viewModel.deleteCloudAccount(username, password, permanent) { result ->
                    accountDeletionBusy = false
                    result.onSuccess {
                        accountDeletionPermanent = null
                        onMessage(if (permanent) "Account permanently deleted and phone data erased" else "Account moved to Trash for 90 days and phone data erased")
                    }.onFailure { onMessage(it.message ?: "Account could not be deleted") }
                }
            }
        )
    }
}

@Composable
private fun AccountInviteQrDialog(serverUrl: String, code: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val link = remember(serverUrl, code) { enrollmentDeepLink(serverUrl, code) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invite a new Venusta user") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                VenustaQrCode(link, "One-use Venusta account invitation", Modifier.fillMaxWidth().aspectRatio(1f))
                Text("Ask your friend to scan this with Venusta. It fills the server address and one-use signup code, but never includes a password.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(code, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        },
        confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("Copy code") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun DeleteCloudAccountDialog(username: String, permanent: Boolean, busy: Boolean, onDismiss: () -> Unit, onDelete: (String, String) -> Unit) {
    var confirmation by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (permanent) "Delete account permanently?" else "Move account to Trash?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (permanent) "This cannot be undone. Personal cloud data is removed immediately, all phones are signed out, and joint group records are anonymized."
                    else "Your account and cloud data will be inaccessible and automatically deleted after 90 days. The server owner can restore it before then."
                )
                Text("Type @$username and enter your password to confirm.", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(confirmation, { confirmation = it.trim() }, enabled = !busy, label = { Text("Username") }, singleLine = true)
                OutlinedTextField(password, { password = it }, enabled = !busy, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && confirmation.equals(username, true) && password.length >= 12,
                onClick = { onDelete(confirmation, password) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text(if (busy) "Deleting…" else if (permanent) "Delete forever" else "Move to Trash") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The other people's servers that host groups this phone shares (ADR 0011). Hidden when there are none. */
@Composable
private fun GroupServersCard(viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    var servers by remember { mutableStateOf(viewModel.groupServers()) }
    var leaving by remember { mutableStateOf<String?>(null) }
    if (servers.isEmpty()) return
    AppCard(Modifier.fillMaxWidth()) {
        Text("Group servers", fontWeight = FontWeight.Bold)
        Text("Groups hosted on other people's servers. Only these groups go there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        servers.forEach { server ->
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(server.serverUrl.removePrefix("https://").removePrefix("http://"), fontWeight = FontWeight.SemiBold)
                    Text("@${server.session.user.username} · ${server.groupIds.size} group(s)", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled = leaving == null, onClick = {
                    leaving = server.serverUrl
                    viewModel.leaveGroupServer(server.serverUrl) { result ->
                        leaving = null
                        servers = viewModel.groupServers()
                        onMessage(result.fold({ "Left the groups on that server" }, { it.message ?: "Could not leave" }))
                    }
                }) { Text(if (leaving == server.serverUrl) "Leaving…" else "Leave") }
            }
        }
    }
}
