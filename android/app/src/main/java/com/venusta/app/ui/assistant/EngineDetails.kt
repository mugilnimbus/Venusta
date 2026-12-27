package com.venusta.app.ui.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.venusta.app.assistant.AssistantUiState
import com.venusta.app.assistant.FinanceAssistantInferenceLocation
import com.venusta.app.assistant.engineLine
import com.venusta.app.ui.theme.VenustaVisuals

/** How full the model's context is, as a ring. Tapping it opens the full telemetry. */
@Composable
internal fun ContextRing(used: Int, limit: Int, onClick: () -> Unit) {
    val fraction = if (limit > 0) (used.toFloat() / limit).coerceIn(0f, 1f) else 0f
    val accents = VenustaVisuals.accents
    val track = accents.glassEdge
    // Calm while there is room; amber, then red, as the conversation nears the limit.
    val colors = when {
        fraction >= .9f -> listOf(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error)
        fraction >= .7f -> listOf(Color(0xFFF5B841), Color(0xFFF08A3C))
        else -> listOf(accents.gradientStart, accents.gradientEnd)
    }
    val percent = (fraction * 100).toInt()
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Show telemetry", onClick = onClick)
            .semantics { contentDescription = "Context $percent percent used. Show telemetry" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(30.dp)) {
            val stroke = 3.5.dp.toPx()
            val inset = stroke / 2
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            if (fraction > 0f) drawArc(
                Brush.sweepGradient(colors + colors.first()), -90f, 360f * fraction.coerceAtLeast(.02f), false, topLeft, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        Text("$percent", style = MaterialTheme.typography.labelSmall, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Everything the session measured, in one place: context, tokens, speed and the last steps. */
@Composable
internal fun TelemetryDialog(state: AssistantUiState, onDismiss: () -> Unit) {
    val t = state.telemetry
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Session telemetry") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow("Model", t.modelName)
                DetailRow("Runs on", t.backend)
                DetailRow("Context in use", "${t.estimatedContextTokens} / ${t.contextLimit} tokens")
                HorizontalDivider()
                DetailRow("Requests", "${t.requestCount}")
                DetailRow("Tool calls", "${t.toolCallCount}")
                DetailRow("Prompt processed", "${t.promptTokensProcessed} tokens")
                DetailRow("Cached prompt", "${t.cachedPromptTokens} tokens")
                DetailRow("Output generated", "${t.outputTokensGenerated} tokens")
                DetailRow("Session total", "${t.totalTokensUsed} tokens")
                DetailRow("Lifetime total", "${state.lifetimeTelemetry.totalTokens} tokens")
                if (t.requestCount > 0) {
                    HorizontalDivider()
                    DetailRow("Last reply", "${t.lastGenerationMilliseconds} ms")
                    DetailRow("First word after", "${t.lastTimeToFirstTokenMilliseconds} ms")
                    DetailRow("Speed", String.format(java.util.Locale.ROOT, "%.1f tokens/s", t.lastTokensPerSecond))
                }
                if (t.trace.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Steps, newest last", style = MaterialTheme.typography.labelLarge)
                    t.trace.takeLast(12).forEach { event ->
                        Text("${event.label}: ${event.detail}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    )
}

/**
 * The engine line under the title. Tapping it offers this phone and the server; a choice that is not
 * set up is shown disabled with what it needs.
 */
@Composable
internal fun EngineSwitch(state: AssistantUiState, onSwitch: (FinanceAssistantInferenceLocation) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clickable(enabled = !state.busy && state.inferenceAvailable) { open = true }
                .semantics { role = Role.Button; contentDescription = "Where the assistant runs: ${state.engineLine()}. Tap to switch." },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(state.engineLine(), style = MaterialTheme.typography.labelMedium, color = VenustaVisuals.accents.muted)
            if (state.inferenceAvailable) Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp), tint = VenustaVisuals.accents.muted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val current = state.settings.inferenceLocation
            listOf(
                Triple(FinanceAssistantInferenceLocation.ON_DEVICE, "This phone", if (state.runtimeInstalled) "Private and offline; adds entries and looks things up" else "Install Nimbus AI to use it"),
                Triple(FinanceAssistantInferenceLocation.PRIVATE_SERVER, "Your server", if (state.remoteConfigured) "Larger model; can also edit, delete and change settings" else "Sign in to your Venusta server to use it")
            ).forEach { (location, label, hint) ->
                val ready = if (location == FinanceAssistantInferenceLocation.ON_DEVICE) state.runtimeInstalled else state.remoteConfigured
                DropdownMenuItem(
                    text = { Column { Text(label); Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    trailingIcon = if (location == current) ({ Icon(Icons.Default.Check, "Selected") }) else null,
                    enabled = ready,
                    onClick = {
                        open = false
                        // The chat stays: the next message opens it on the new place with the whole conversation.
                        if (location != current) onSwitch(location)
                    }
                )
            }
        }
    }
}
