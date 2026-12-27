package com.venusta.app.ui.invoice

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.invoice.InvoiceScanProgress
import com.venusta.app.invoice.InvoiceScanStage
import com.venusta.app.invoice.MAX_INVOICE_PDF_PAGES
import com.venusta.app.ui.ActionTile
import com.venusta.app.ui.AppCard
import java.io.File

@Composable
internal fun InvoiceProgressTimeline(progress: InvoiceScanProgress, mode: InvoiceScanMode, modifier: Modifier = Modifier) {
    val stages = if (mode == InvoiceScanMode.LOCAL_VISION_AI && progress.fallbackMessage == null) listOf(
        InvoiceScanStage.PREPARING, InvoiceScanStage.CONNECTING_AI, InvoiceScanStage.AI_READING,
        InvoiceScanStage.PARSING, InvoiceScanStage.CATEGORISING, InvoiceScanStage.VALIDATING, InvoiceScanStage.READY
    ) else listOf(
        InvoiceScanStage.PREPARING, InvoiceScanStage.READING_IMAGE, InvoiceScanStage.IMPROVING_OCR,
        InvoiceScanStage.PARSING, InvoiceScanStage.CATEGORISING, InvoiceScanStage.VALIDATING, InvoiceScanStage.READY
    )
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(progress.stage.title, fontWeight = FontWeight.Bold)
                        Text(progress.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { ((stages.indexOf(progress.stage).coerceAtLeast(0) + .35f) / stages.size).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        progress.fallbackMessage?.let { fallback -> item { Text(fallback, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall) } }
        items(stages) { stage ->
            val complete = stage in progress.completed || progress.stage == InvoiceScanStage.READY
            val active = progress.stage == stage
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when { complete -> Icons.Default.CheckCircle; active -> Icons.Default.RadioButtonChecked; else -> Icons.Default.RadioButtonUnchecked },
                    null,
                    tint = if (complete || active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.width(12.dp))
                Text(stage.title, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, color = if (active || complete) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            AppCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("The invoice stays on this phone. Nothing is added to your ledger until you review and save it.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.InvoiceSourceChooser(
    modelAvailable: Boolean,
    scanMode: InvoiceScanMode,
    error: String?,
    scanNote: String,
    onScanNote: (String) -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit
) {
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Processed only on this phone", fontWeight = FontWeight.Bold)
                    Text(
                        if (scanMode == InvoiceScanMode.LOCAL_VISION_AI && modelAvailable) "Your active local vision model reads this image, then Venusta validates every item and category before review."
                        else if (scanMode == InvoiceScanMode.LOCAL_VISION_AI) "Direct vision is selected, but Nimbus AI is not installed. Change the reading method in Settings or install Nimbus AI 2.1."
                        else if (modelAvailable) "Two OCR passes read the invoice; the separate Nimbus AI app prefers existing categories and may show one review-only proposal."
                        else "Bundled OCR and safe matching are ready. The optional Nimbus AI can be installed separately.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        ActionTile("Take invoice photo", "Use a bright, flat image with the complete total visible", Icons.Default.PhotoCamera, onCamera)
        OutlinedTextField(
            value = scanNote,
            onValueChange = onScanNote,
            label = { Text("Note for this scan (optional)") },
            placeholder = { Text("Example: This is a yearly software renewal paid for work") },
            supportingText = { Text("Sent only to the local AI as context and saved with the payment. Printed amounts still control the total.") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        ActionTile("Choose invoice image or PDF", "Open a photo or a PDF of up to $MAX_INVOICE_PDF_PAGES pages", Icons.Default.PhotoLibrary, onGallery)
        AppCard(Modifier.fillMaxWidth()) {
            Text("Review rule", fontWeight = FontWeight.Bold)
            Text("Existing categories are preferred. When none fits, the local model suggests a new one and you accept it or choose another. It can also suggest the record type; loans, subscriptions, and transfers must use their dedicated setup because their accounting is different.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

internal fun createInvoiceCaptureUri(context: android.content.Context): Uri {
    val directory = File(context.cacheDir, "invoice_captures").apply { mkdirs() }
    val file = File.createTempFile("invoice-", ".jpg", directory)
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}
