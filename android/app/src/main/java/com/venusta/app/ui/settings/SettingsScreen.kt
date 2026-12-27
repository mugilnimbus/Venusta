package com.venusta.app.ui.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.FinanceState
import com.venusta.app.data.SyncPhase
import com.venusta.app.sync.VenustaLink
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.CategoryBadge
import com.venusta.app.ui.PageHeader
import com.venusta.app.ui.SectionTitle

private enum class SettingsPage(val title: String, val subtitle: String) {
    OVERVIEW("Settings", "Everything organised in one place"),
    APPEARANCE_HOME("Appearance & Home", "Theme, accent colour, and dashboard layout"),
    PROFILE_ACCOUNTS("Profile & accounts", "Identity, currency, banks, cash, cards, and wallets"),
    CYCLE_REMINDERS("Cycle & reminders", "Monthly boundaries and payment alerts"),
    SYNC_BACKUP("Sync & backup", "Private cloud connection and portable copies"),
    PRIVACY_SECURITY("Privacy & security", "App lock, screen protection, and local storage"),
    ADVANCED("Advanced options", "AI assistant, invoice intelligence, and Nimbus AI controls"),
    ABOUT("About", "Build information and local reset")
}

private fun SettingsPage.icon() = when (this) {
    SettingsPage.OVERVIEW -> Icons.Default.Settings
    SettingsPage.APPEARANCE_HOME -> Icons.Default.Palette
    SettingsPage.PROFILE_ACCOUNTS -> Icons.Default.AccountBalance
    SettingsPage.CYCLE_REMINDERS -> Icons.Default.NotificationsActive
    SettingsPage.SYNC_BACKUP -> Icons.Default.CloudSync
    SettingsPage.PRIVACY_SECURITY -> Icons.Default.Security
    SettingsPage.ADVANCED -> Icons.Default.Tune
    SettingsPage.ABOUT -> Icons.Default.Info
}

@Composable
private fun SettingsDestinationRow(
    page: SettingsPage,
    onClick: () -> Unit,
    divider: Boolean = true
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0f),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Open ${page.title}" }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryBadge(page.icon(), MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(page.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                Text(page.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (divider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f))
}

@Composable
private fun SettingsOverview(onOpen: (SettingsPage) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsOverviewSection(
            title = "Personalisation",
            description = "Make Venusta fit how you manage money",
            icon = Icons.Default.DashboardCustomize
        ) {
            SettingsDestinationRow(SettingsPage.APPEARANCE_HOME, { onOpen(SettingsPage.APPEARANCE_HOME) })
            SettingsDestinationRow(SettingsPage.PROFILE_ACCOUNTS, { onOpen(SettingsPage.PROFILE_ACCOUNTS) })
            SettingsDestinationRow(SettingsPage.CYCLE_REMINDERS, { onOpen(SettingsPage.CYCLE_REMINDERS) }, divider = false)
        }
        SettingsOverviewSection(
            title = "Data & protection",
            description = "Control storage, transfer, and access",
            icon = Icons.Default.Shield
        ) {
            SettingsDestinationRow(SettingsPage.SYNC_BACKUP, { onOpen(SettingsPage.SYNC_BACKUP) })
            SettingsDestinationRow(SettingsPage.PRIVACY_SECURITY, { onOpen(SettingsPage.PRIVACY_SECURITY) }, divider = false)
        }
        SettingsOverviewSection(
            title = "More",
            description = "Power-user controls and app information",
            icon = Icons.Default.MoreHoriz
        ) {
            SettingsDestinationRow(SettingsPage.ADVANCED, { onOpen(SettingsPage.ADVANCED) })
            SettingsDestinationRow(SettingsPage.ABOUT, { onOpen(SettingsPage.ABOUT) }, divider = false)
        }
    }
}

@Composable
private fun SettingsOverviewSection(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Column {
        SectionTitle(title, icon = icon, description = description)
        Spacer(Modifier.height(12.dp))
        AppCard(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingsScreen(
    state: FinanceState,
    viewModel: FinanceViewModel,
    modifier: Modifier = Modifier,
    venustaLink: VenustaLink? = null,
    onBack: () -> Unit = {},
    onLinkConsumed: () -> Unit = {},
    onScanQr: () -> Unit = {}
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.OVERVIEW) }
    var message by remember { mutableStateOf<String?>(null) }
    val connect = remember { CloudConnectState() }
    val sync by viewModel.syncState.collectAsStateWithLifecycle()
    val say: (String) -> Unit = { message = it }
    LaunchedEffect(venustaLink) {
        venustaLink?.let { link ->
            connect.open(link, sync.phase != SyncPhase.SIGNED_OUT, viewModel.serverUrl())?.let(say)
            onLinkConsumed()
        }
    }
    BackHandler(enabled = page != SettingsPage.OVERVIEW) { page = SettingsPage.OVERVIEW }
    val listState = remember(page) { LazyListState() }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        // Settings shows no dock, so it needs only the usual bottom space.
        contentPadding = PaddingValues(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 36.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        item {
            PageHeader(page.title, page.subtitle, page.icon()) {
                if (page == SettingsPage.OVERVIEW) IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Close settings") }
                else IconButton(onClick = { page = SettingsPage.OVERVIEW }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Settings") }
            }
        }
        item(key = page) {
            Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
                when (page) {
                    SettingsPage.OVERVIEW -> SettingsOverview { page = it }
                    SettingsPage.APPEARANCE_HOME -> AppearanceAndHomePage(state, viewModel)
                    SettingsPage.PROFILE_ACCOUNTS -> ProfileAndAccountsPage(state, viewModel, say)
                    SettingsPage.CYCLE_REMINDERS -> CycleAndRemindersPage(state, viewModel, say)
                    SettingsPage.SYNC_BACKUP -> {
                        CloudAccountSettings(viewModel, connect, onScanQr, say)
                        BackupSettings(state, viewModel, say)
                    }
                    SettingsPage.PRIVACY_SECURITY -> PrivacyPage(state, viewModel)
                    SettingsPage.ADVANCED -> AdvancedPage(state, viewModel, say)
                    SettingsPage.ABOUT -> AboutPage(viewModel, say)
                }
            }
        }
        item { Spacer(Modifier.height(20.dp)) }
    }
    CloudConnectDialogs(connect, viewModel, say)
    message?.let { text ->
        AlertDialog(onDismissRequest = { message = null }, title = { Text(text) }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } })
    }
}
