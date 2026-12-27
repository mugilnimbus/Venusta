package com.venusta.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Launch
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.venusta.app.FinanceViewModel
import com.venusta.app.ai.AiRuntimeClient
import com.venusta.app.data.FinanceState
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.SectionTitle

/** The assistant and the way invoices are read. */
@Composable
internal fun AdvancedPage(state: FinanceState, viewModel: FinanceViewModel, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val aiRuntime = remember(context) { AiRuntimeClient(context.applicationContext) }
    var aiRuntimeInstalled by remember { mutableStateOf(aiRuntime.isInstalled()) }
    val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
    SectionTitle("Venusta assistant", icon = Icons.Default.AutoAwesome, description = "Control its location, style, tool limit, and telemetry")
    AssistantSettingsCard(
        settings = assistantState.settings,
        runtimeInstalled = aiRuntimeInstalled,
        remoteConfigured = assistantState.remoteConfigured,
        remoteStatus = assistantState.remoteStatus,
        remoteStatusError = assistantState.remoteStatusError,
        lifetimeTelemetry = assistantState.lifetimeTelemetry,
        traceSummary = assistantState.traceSummary,
        onSave = viewModel::updateAssistantSettings,
        onRestore = viewModel::restoreAssistantSettings,
        onTestRemote = viewModel::testAssistantServer,
        onResetTelemetry = viewModel::resetAssistantTelemetry,
        onOpenRuntime = {
            aiRuntimeInstalled = aiRuntime.isInstalled()
            if (!aiRuntime.openRuntime()) onMessage("Install the Nimbus AI APK first.")
        }
    )
    SectionTitle("Invoice scanning", icon = Icons.Default.DocumentScanner, description = "Choose how receipt images are read on this phone")
    AppCard(Modifier.fillMaxWidth()) {
        Text("Reading method", fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        InvoiceScanMode.entries.forEach { option ->
            Surface(
                onClick = { viewModel.edits.preferences.updateInvoiceScanMode(option) },
                shape = MaterialTheme.shapes.large,
                color = if (state.invoiceScanMode == option) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = state.invoiceScanMode == option, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(option.label, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (option == InvoiceScanMode.ENHANCED_OCR) "Fast multi-pass OCR, then optional text categorisation. Works without the Nimbus AI app."
                            else "A compatible vision model reads the image directly. It remains on this phone and falls back to OCR if unavailable.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp)); HorizontalDivider(); Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (aiRuntimeInstalled) Icons.Default.CheckCircle else Icons.Default.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (aiRuntimeInstalled) "Nimbus AI installed" else "Safe invoice scanner ready", fontWeight = FontWeight.Bold)
                Text(
                    if (aiRuntimeInstalled) "Models and inference are managed in the separate Nimbus AI app."
                    else "Enhanced OCR and existing-category rules work without any model app.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Every scan uses your current category list and recent choices. A model may propose a new category, but only you can add it. It cannot save transactions.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                aiRuntimeInstalled = aiRuntime.isInstalled()
                if (!aiRuntime.openRuntime()) onMessage("Install the Nimbus AI APK first. Invoice OCR and safe matching still work without it.")
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(if (aiRuntimeInstalled) Icons.AutoMirrored.Filled.Launch else Icons.Default.Info, null)
            Spacer(Modifier.width(8.dp))
            Text(if (aiRuntimeInstalled) "Open Nimbus AI" else "About Nimbus AI")
        }
        Text(
            if (state.invoiceScanMode == InvoiceScanMode.LOCAL_VISION_AI) "Venusta grants one-time read access to the selected invoice image. Nimbus AI receives no ledger access and cannot save transactions."
            else "Venusta sends only recognised item text for optional categorisation. Nimbus AI receives no image or ledger access.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
