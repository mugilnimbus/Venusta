package com.venusta.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.FinanceViewModel
import com.venusta.app.data.AppBaseTheme
import com.venusta.app.data.AppColorTheme
import com.venusta.app.data.FinanceState
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.theme.themeAccentPalette

/** Night or Pearl, the glow colour, and which panels Home shows. */
@Composable
internal fun AppearanceAndHomePage(state: FinanceState, viewModel: FinanceViewModel) {
    SectionTitle("Appearance", icon = Icons.Default.Palette, description = "Night or Pearl, and the glow colour")
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Palette, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Look", fontWeight = FontWeight.Bold)
                Text("Choose Night or Pearl, then the colour of the glow.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Base theme", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(
            "System default follows your phone. Pearl and Night stay fixed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppBaseTheme.entries.forEach { theme ->
                FilterChip(
                    selected = state.baseTheme == theme,
                    onClick = { viewModel.edits.preferences.updateBaseTheme(theme) },
                    label = { Text(theme.label) },
                    leadingIcon = {
                        Icon(
                            when (theme) {
                                AppBaseTheme.SYSTEM -> Icons.Default.SettingsBrightness
                                AppBaseTheme.LIGHT -> Icons.Default.LightMode
                                AppBaseTheme.DARK -> Icons.Default.DarkMode
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Glow colour", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(
            "Changes the glow behind the glass and the colour of main actions. Money colours stay the same.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppColorTheme.entries.forEach { theme ->
                val palette = themeAccentPalette(theme)
                FilterChip(
                    selected = state.colorTheme == theme,
                    onClick = { viewModel.edits.preferences.updateColorTheme(theme) },
                    label = { Text(theme.label) },
                    leadingIcon = {
                        Box(
                            Modifier.size(16.dp).background(
                                Brush.linearGradient(listOf(palette.glowA, palette.glowB)),
                                CircleShape
                            )
                        )
                    }
                )
            }
        }
        Text(
            "Both choices update immediately. They are saved on this phone and included in backups.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    SectionTitle("Home layout", icon = Icons.Default.ViewAgenda, description = "Show only the panels that are useful to you")
    AppCard(Modifier.fillMaxWidth()) {
        Text("Your Overview card always stays visible. Everything below it can be switched on or off without deleting any money or history.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        HomePanelSwitch("This cycle cash requirement", "Paid, still due, expected outgo, and money left after commitments", state.homePanels.showCashRequirement) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showCashRequirement = it)) }
        HomePanelSwitch("Upcoming payments", "Next loan and scheduled-payment reminders", state.homePanels.showUpcomingPayments) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showUpcomingPayments = it)) }
        HomePanelSwitch("Investments summary", "Portfolio value and return preview", state.homePanels.showInvestments) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showInvestments = it)) }
        HomePanelSwitch("Available by account", "Cash, bank, savings, and wallet balances", state.homePanels.showAccountBalances) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showAccountBalances = it)) }
        HomePanelSwitch("Cards and liabilities", "Credit cards and other account balances you owe", state.homePanels.showCreditCards) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showCreditCards = it)) }
        HomePanelSwitch("Loans", "Borrowing and lending balances", state.homePanels.showLoans) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showLoans = it)) }
        HomePanelSwitch("Subscriptions and schedules", "Manage repeating payments", state.homePanels.showSubscriptions) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showSubscriptions = it)) }
        HomePanelSwitch("Current-cycle budgets", "Category limits for your custom monthly cycle", state.homePanels.showCurrentCycleBudgets) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showCurrentCycleBudgets = it)) }
        HomePanelSwitch("Spending chart", "Overall category donut and legend", state.homePanels.showSpendingChart, divider = false) { viewModel.edits.preferences.updateHomePanels(state.homePanels.copy(showSpendingChart = it)) }
    }
}
