package com.venusta.app.ui.invoice

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.ScannedPhoto
import com.venusta.app.data.ScannedPhotos
import com.venusta.app.invoice.InvoiceScanProgress
import com.venusta.app.invoice.InvoiceScanStage
import com.venusta.app.ledger.money
import com.venusta.app.ui.CategoryBadge
import com.venusta.app.ui.PictureViewer
import com.venusta.app.ui.entry.DetailsGroup
import com.venusta.app.ui.entry.EditorHint
import com.venusta.app.ui.entry.EditorLabel
import com.venusta.app.ui.entry.NoteLine
import com.venusta.app.ui.entry.friendlyDate
import com.venusta.app.ui.glass
import com.venusta.app.ui.rememberScannedPhoto
import com.venusta.app.ui.saveScannedPhoto
import com.venusta.app.ui.theme.VenustaVisuals
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** The step that runs now, and how far the scan is. */
@Composable
internal fun InvoiceProgress(progress: InvoiceScanProgress, mode: InvoiceScanMode, modifier: Modifier = Modifier) {
    val reading = if (mode == InvoiceScanMode.LOCAL_VISION_AI && progress.fallbackMessage == null) listOf(InvoiceScanStage.CONNECTING_AI, InvoiceScanStage.AI_READING)
    else listOf(InvoiceScanStage.READING_IMAGE, InvoiceScanStage.IMPROVING_OCR)
    val stages = listOf(InvoiceScanStage.PREPARING) + reading + listOf(InvoiceScanStage.PARSING, InvoiceScanStage.CATEGORISING, InvoiceScanStage.VALIDATING, InvoiceScanStage.READY)
    Column(modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(18.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(progress.stage.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        LinearProgressIndicator({ ((stages.indexOf(progress.stage).coerceAtLeast(0) + .35f) / stages.size).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        progress.fallbackMessage?.let { EditorHint(it) }
    }
}

/** Where the invoice comes from, and below it every photo that was scanned before. */
@Composable
internal fun InvoiceStart(photos: ScannedPhotos, error: String?, scanNote: String, onScanNote: (String) -> Unit, onCamera: () -> Unit, onFile: () -> Unit, modifier: Modifier = Modifier) {
    val history by photos.all.collectAsState()
    var open by remember { mutableStateOf<ScannedPhoto?>(null) }
    LaunchedEffect(photos) { photos.load() }
    LazyColumn(modifier, contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "source") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SourceTile("Camera", Icons.Default.PhotoCamera, Modifier.weight(1f), onCamera)
                SourceTile("Image or PDF", Icons.Default.PhotoLibrary, Modifier.weight(1f), onFile)
            }
        }
        error?.let { item(key = "error") { EditorHint(it, error = true) } }
        item(key = "note") { DetailsGroup { NoteLine(scanNote, onScanNote, divider = false) } }
        if (history.isNotEmpty()) {
            item(key = "history") { EditorLabel("Scanned before") }
            items(history, key = { it.id }) { photo -> HistoryRow(photo, photos) { open = photo } }
        }
    }
    open?.let { HistoryPhoto(it, photos) { open = null } }
}

@Composable
private fun SourceTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val accents = VenustaVisuals.accents
    Surface(onClick, modifier, shape = RoundedCornerShape(20.dp), color = accents.glass, border = BorderStroke(1.dp, accents.glassEdge)) {
        Column(Modifier.padding(vertical = 22.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            CategoryBadge(icon, MaterialTheme.colorScheme.primary)
            Text(label, fontWeight = FontWeight.SemiBold)
        }
    }
}

private val ScannedPhoto.title get() = merchant.ifBlank { "Not read" }

@Composable
private fun HistoryRow(photo: ScannedPhoto, photos: ScannedPhotos, onOpen: () -> Unit) {
    val preview = rememberScannedPhoto(photos, photo.id, shortSide = 120).picture
    val shape = RoundedCornerShape(12.dp)
    val date = photo.epochDay?.let(LocalDate::ofEpochDay) ?: Instant.ofEpochMilli(photo.takenAtMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    Row(Modifier.fillMaxWidth().clip(shape).clickable(onClickLabel = "Open photo", onClick = onOpen).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(shape).glass(shape), contentAlignment = Alignment.Center) {
            if (preview == null) Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, Modifier.size(20.dp), tint = VenustaVisuals.accents.muted)
            else Image(preview, null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(photo.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(friendlyDate(date), style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
        }
        if (photo.totalMinor > 0) Text(money(photo.totalMinor, photo.currencyCode), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HistoryPhoto(photo: ScannedPhoto, photos: ScannedPhotos, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var askDelete by remember { mutableStateOf(false) }
    val loaded = rememberScannedPhoto(photos, photo.id)
    loaded.picture?.let { picture -> PictureViewer(picture, photo.title, onClose, onDelete = { askDelete = true }) { saveScannedPhoto(it, photos, photo.id, photo.title) } }
    if (askDelete || (!loaded.loading && loaded.picture == null)) AlertDialog(
        onDismissRequest = { if (loaded.picture == null) onClose() else askDelete = false },
        title = { Text(if (loaded.picture == null) "This photo cannot be opened" else "Delete this photo?") },
        text = { Text("Its entry stays in your ledger.") },
        confirmButton = { TextButton(onClick = { scope.launch { photos.delete(photo.id); onClose() } }) { Text("Delete photo") } },
        dismissButton = { TextButton(onClick = { if (loaded.picture == null) onClose() else askDelete = false }) { Text("Cancel") } }
    )
}

internal fun createInvoiceCaptureUri(context: android.content.Context): Uri {
    val directory = File(context.cacheDir, "invoice_captures").apply { mkdirs() }
    val file = File.createTempFile("invoice-", ".jpg", directory)
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}
