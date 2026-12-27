package com.venusta.app.ui.settings

import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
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
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.FinanceState
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle

/** App lock, screenshots, and how data is protected. */
@Composable
internal fun PrivacyPage(state: FinanceState, viewModel: FinanceViewModel) {
    val context = LocalContext.current
    val privacyAuthenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    val privacyAuthenticationAvailable = remember {
        BiometricManager.from(context).canAuthenticate(privacyAuthenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }
    SectionTitle("Sharing and privacy", icon = Icons.Default.Security, description = "How local and synced information is protected")
    AppCard(Modifier.fillMaxWidth()) {
        HomePanelSwitch(
            title = "App lock",
            description = if (privacyAuthenticationAvailable) "Require phone authentication after Venusta has been in the background" else "Set a phone PIN, password, pattern, face, or fingerprint before enabling this",
            checked = state.privacy.appLockEnabled,
            onChecked = { enabled ->
                if (privacyAuthenticationAvailable) viewModel.edits.preferences.updatePrivacyPreferences(state.privacy.copy(appLockEnabled = enabled))
            }
        )
        HomePanelSwitch(
            title = "Hide app preview",
            description = "Prevent financial screens appearing in the recent-apps preview on supported Android versions",
            checked = state.privacy.hideInRecents,
            onChecked = { viewModel.edits.preferences.updatePrivacyPreferences(state.privacy.copy(hideInRecents = it)) }
        )
        HomePanelSwitch(
            title = "Block screenshots and screen sharing",
            description = "Use Android secure-window protection while Venusta is visible",
            checked = state.privacy.blockScreenshots,
            onChecked = { viewModel.edits.preferences.updatePrivacyPreferences(state.privacy.copy(blockScreenshots = it)) }
        )
        if (state.privacy.appLockEnabled) {
            Text("Relock after ${state.privacy.relockAfterSeconds} seconds in the background", fontWeight = FontWeight.SemiBold)
            Slider(
                value = state.privacy.relockAfterSeconds.toFloat(),
                onValueChange = { viewModel.edits.preferences.updatePrivacyPreferences(state.privacy.copy(relockAfterSeconds = (it / 15).toInt() * 15)) },
                valueRange = 0f..300f,
                steps = 19
            )
            Text("0 seconds locks immediately. The maximum is 5 minutes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Local-first storage", fontWeight = FontWeight.Bold)
                Text("Personal records remain in this app and work offline.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Security, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Encrypted private connection", fontWeight = FontWeight.Bold)
                Text("Sign-in tokens are protected by this phone's secure key store. The app queues changes while your computer is offline.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
