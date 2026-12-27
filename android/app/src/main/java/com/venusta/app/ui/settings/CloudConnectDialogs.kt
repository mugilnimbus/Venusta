package com.venusta.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.venusta.app.FinanceViewModel
import com.venusta.app.assistant.matches
import com.venusta.app.data.UsernameAvailabilityResponse
import com.venusta.app.sync.EnrollmentLink
import com.venusta.app.sync.GroupInviteLink
import com.venusta.app.sync.VenustaLink
import kotlinx.coroutines.delay

/** A sign-in, or a new account when [create] is true, filled from a scanned QR code when there was one. */
internal data class SignInRequest(val create: Boolean, val serverUrl: String = "", val inviteCode: String = "")

/** Which dialog for connecting to a server is open. */
internal class CloudConnectState {
    var signIn by mutableStateOf<SignInRequest?>(null)
    /** The invite code to join a group with on the phone's own server; empty when the user types it. */
    var joinCode by mutableStateOf<String?>(null)
    /** ADR 0011: a group invitation from a server that is not this phone's own server. */
    var otherServerInvite by mutableStateOf<GroupInviteLink?>(null)

    fun openSignIn(create: Boolean) { signIn = SignInRequest(create) }

    /** Opens the dialog for a scanned or tapped link. Returns the reason when this phone cannot use it. */
    fun open(link: VenustaLink, signedIn: Boolean, ownServerUrl: String): String? {
        val sameServer = ownServerUrl.trimEnd('/') == link.serverUrl.trimEnd('/')
        when (link) {
            is GroupInviteLink -> if (signedIn && sameServer) joinCode = link.inviteCode else otherServerInvite = link
            is EnrollmentLink -> {
                if (signedIn) return when {
                    link.inviteCode != null -> "This QR creates a new account. Sign out before using it on this phone."
                    sameServer -> "This phone is already connected to this server."
                    else -> "This QR is for another server address. Sign out, then scan it again to sign in there."
                }
                signIn = SignInRequest(link.inviteCode != null, link.serverUrl, link.inviteCode.orEmpty())
            }
        }
        return null
    }
}

@Composable
internal fun CloudConnectDialogs(connect: CloudConnectState, viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    connect.signIn?.let { SignInDialog(it, viewModel, onDismiss = { connect.signIn = null }, onMessage) }
    connect.joinCode?.let { JoinGroupDialog(it, viewModel, onDismiss = { connect.joinCode = null }, onMessage) }
    connect.otherServerInvite?.let { JoinOtherServerDialog(it, viewModel, onDismiss = { connect.otherServerInvite = null }, onMessage) }
}

@Composable
private fun SignInDialog(request: SignInRequest, viewModel: FinanceViewModel, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    var serverUrl by remember(request) {
        mutableStateOf(request.serverUrl.ifBlank { viewModel.serverUrl() })
    }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf(viewModel.state.value.ownerName.takeUnless { it == "You" } ?: "") }
    var password by remember { mutableStateOf("") }
    var inviteCode by remember(request) { mutableStateOf(request.inviteCode) }
    var busy by remember { mutableStateOf(false) }
    var availability by remember { mutableStateOf<UsernameAvailabilityResponse?>(null) }
    val latestUsername by rememberUpdatedState(username)
    LaunchedEffect(username, serverUrl, request.create) {
        availability = null
        if (request.create && serverUrl.isNotBlank() && username.matches(Regex("[A-Za-z0-9._-]{3,64}"))) {
            delay(450)
            val checked = username
            viewModel.checkUsername(serverUrl, checked) { result ->
                if (latestUsername == checked) availability = result.getOrNull()
            }
        }
    }
    AlertDialog(
        onDismissRequest = {
            if (!busy) { onDismiss() }
        },
        title = { Text(if (request.create) "Create private account" else "Sign in") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("Server address") }, placeholder = { Text("https://finance.your-tailnet.ts.net") }, singleLine = true)
                if (request.create) {
                    OutlinedTextField(inviteCode, { inviteCode = it }, label = { Text("Registration invite code") }, singleLine = true)
                }
                OutlinedTextField(
                    username, { username = it.trim() }, label = { Text("Username") }, singleLine = true,
                    supportingText = {
                        Text(if (request.create) availability?.message ?: "Your unique sign-in ID" else "Your unique sign-in ID")
                    },
                    isError = request.create && availability?.let { !it.available } == true
                )
                if (request.create) OutlinedTextField(displayName, { displayName = it }, label = { Text("Name") }, supportingText = { Text("Shown to friends; it does not need to be unique") }, singleLine = true)
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text("Your password is sent only to your private server. It is not stored on this phone.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank() && password.length >= 12 && (!request.create || (inviteCode.isNotBlank() && displayName.isNotBlank() && availability?.available == true)), onClick = {
                busy = true
                val done: (Result<Unit>) -> Unit = { result ->
                    busy = false
                    result.onSuccess {
                        onDismiss()
                        onMessage(if (request.create) "Account created and synced" else "Signed in and synced")
                    }
                        .onFailure { onMessage(it.message ?: "Could not connect") }
                }
                if (request.create) viewModel.register(serverUrl, inviteCode, username, displayName, password, done)
                else viewModel.login(serverUrl, username, password, done)
            }) { Text(if (busy) "Connecting…" else if (request.create) "Create" else "Sign in") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = {
            onDismiss()
        }) { Text("Cancel") } }
    )
}

@Composable
private fun JoinOtherServerDialog(link: GroupInviteLink, viewModel: FinanceViewModel, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val known = remember(link) { viewModel.groupServers().any { it.serverUrl == link.serverUrl.trimEnd('/') } }
    var username by remember(link) { mutableStateOf("") }
    var password by remember(link) { mutableStateOf("") }
    var busy by remember(link) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Join a group on another server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(link.serverUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Text(
                    if (known) "You already have a group account on this server. The group joins it."
                    else "This server hosts the group. Create a group account there: it shares only this group. Your own records stay on this phone and on your own server.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!known) {
                    OutlinedTextField(username, { username = it }, label = { Text("Username on that server") }, singleLine = true)
                    OutlinedTextField(password, { password = it }, label = { Text("New password (12+ characters)") }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (known || (username.isNotBlank() && password.length >= 12)), onClick = {
                busy = true
                viewModel.joinGroupOnServer(link.serverUrl, link.inviteCode, username, password) { result ->
                    busy = false
                    result.onSuccess { onDismiss(); onMessage("Shared group joined") }
                        .onFailure { onMessage(it.message ?: "Could not join group") }
                }
            }) { Text(if (busy) "Joining…" else "Join") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { onDismiss() }) { Text("Cancel") } }
    )
}

@Composable
private fun JoinGroupDialog(initialCode: String, viewModel: FinanceViewModel, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    var code by remember(initialCode) { mutableStateOf(initialCode) }
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text("Join a shared group") },
        text = { OutlinedTextField(code, { code = it }, label = { Text("Invite code") }, singleLine = true) },
        confirmButton = {
            TextButton(enabled = code.isNotBlank(), onClick = {
                viewModel.joinGroup(code) { result ->
                    result.onSuccess { onDismiss(); onMessage("Shared group joined") }
                        .onFailure { onMessage(it.message ?: "Could not join group") }
                }
            }) { Text("Join") }
        },
        dismissButton = { TextButton(onClick = { onDismiss() }) { Text("Cancel") } }
    )
}
