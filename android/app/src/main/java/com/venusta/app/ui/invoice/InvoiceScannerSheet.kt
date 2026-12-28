package com.venusta.app.ui.invoice

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.ScannedPhoto
import com.venusta.app.data.ScannedPhotos
import com.venusta.app.data.TransactionType
import com.venusta.app.data.incomeCategories
import com.venusta.app.invoice.CategoryHistoryExample
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.invoice.InvoiceImageReader
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.invoice.InvoiceScanProgress
import com.venusta.app.invoice.InvoiceScanStage
import com.venusta.app.invoice.OnDeviceInvoiceScanner
import com.venusta.app.invoice.ScannedRecordType
import com.venusta.app.ledger.money
import com.venusta.app.ui.EntryEditorHeader
import com.venusta.app.ui.KeepScreenOn
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.entry.EditorHint
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceScannerSheet(
    currencyCode: String,
    categories: List<String>,
    history: List<CategoryHistoryExample>,
    accounts: List<FinancialAccount>,
    scanMode: InvoiceScanMode,
    /** Keeps every scanned photo, and lists it on the first page. */
    photos: ScannedPhotos,
    onDismiss: () -> Unit,
    onSave: (merchant: String, date: LocalDate, account: String, lines: List<InvoiceLineCandidate>, type: TransactionType, scanNote: String, minuteOfDay: Int?, paymentMethod: String) -> Int,
    onSaved: () -> Unit,
    incomeCategories: List<String> = emptyList(),
    /** An invoice the assistant already read; the sheet opens on its review. */
    initialAnalysis: InvoiceAnalysis? = null,
    initialAccount: String? = null
) {
    val draft = rememberEntryDraft(if (initialAnalysis != null) "assistant-invoice" else "invoice")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember(context) { OnDeviceInvoiceScanner(context.applicationContext) }
    var cameraUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Uri?>(null) }
    var analysis by draft.remember("analysis") { mutableStateOf<InvoiceAnalysis?>(null) }
    /** The kept photo of [analysis]; null for an invoice from the chat, whose photo the chat keeps. */
    var photoId by draft.remember("photoId") { mutableStateOf<String?>(null) }
    var account by draft.remember("account") { mutableStateOf(initialAccount ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    LaunchedEffect(initialAnalysis) {
        if (initialAnalysis != null) { analysis = initialAnalysis }
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanNote by draft.remember("scanNote") { mutableStateOf("") }
    var progress by remember { mutableStateOf(InvoiceScanProgress(InvoiceScanStage.PREPARING)) }

    suspend fun describePhoto(read: InvoiceAnalysis) {
        photoId?.let { photos.describe(it, read.merchant, read.date.toEpochDay(), read.totalMinor, currencyCode) }
    }

    fun scan(uri: Uri) {
        draft.forgetFields("review:")
        busy = true
        error = null
        analysis = null
        photoId = null
        scope.launch {
            val id = UUID.randomUUID().toString()
            // An unreadable file has no photo to keep; the scan then says why.
            runCatching { photos.add(ScannedPhoto(id, System.currentTimeMillis()), InvoiceImageReader(context.applicationContext).keptCopy(uri)) }
                .onSuccess { photoId = id }
                .onFailure { if (it is CancellationException) throw it }
            scanner.scan(uri, categories, history, scanMode, scanNote, currencyCode = currencyCode) { progress = it }
                .onSuccess { analysis = it; describePhoto(it) }
                .onFailure { error = it.message ?: "This invoice could not be read" }
            busy = false
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val uri = cameraUri
        if (captured && uri != null) scan(uri) else if (captured) error = "The camera image could not be opened"
    }
    fun openCamera() {
        runCatching { createInvoiceCaptureUri(context) }
            .onSuccess { uri -> cameraUri = uri; camera.launch(uri) }
            .onFailure { error = it.message ?: "The camera could not be opened" }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else error = "Camera permission is required to take an invoice photo. You can still choose an existing image."
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scan(uri)
    }

    ProtectedEntrySheet(onDismiss, locked = busy) {
        if (busy) KeepScreenOn()
        Column(Modifier.fillMaxWidth().fillMaxHeight(.96f).navigationBarsPadding().imePadding().padding(horizontal = 18.dp)) {
            EntryEditorHeader("Scan an invoice", draft.takeIf { analysis != null }, false, onDismiss, enabled = !busy)
            when {
                busy -> InvoiceProgress(progress, scanMode, Modifier.fillMaxWidth().weight(1f))
                analysis == null -> InvoiceStart(
                    photos = photos,
                    error = error,
                    scanNote = scanNote,
                    onScanNote = { scanNote = it.take(1_500) },
                    onCamera = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                        else cameraPermission.launch(Manifest.permission.CAMERA)
                    },
                    onFile = { gallery.launch(arrayOf("image/*", "application/pdf")) },
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
                else -> {
                    val current = analysis!!
                    InvoiceReview(
                        draft = draft,
                        analysis = current,
                        currencyCode = currencyCode,
                        categories = if (current.suggestedRecordType == ScannedRecordType.INCOME && incomeCategories.isNotEmpty()) incomeCategories else categories,
                        accounts = accounts,
                        account = account,
                        onAccount = { account = it },
                        onAnalysis = { changed ->
                            // Lines keep only categories of the chosen record type.
                            val typeChanged = changed.suggestedRecordType != current.suggestedRecordType &&
                                ScannedRecordType.INCOME in setOf(changed.suggestedRecordType, current.suggestedRecordType)
                            analysis = if (!typeChanged) changed else {
                                val allowed = if (changed.suggestedRecordType == ScannedRecordType.INCOME && incomeCategories.isNotEmpty()) incomeCategories else categories
                                val fallback = allowed.firstOrNull { it.equals("Other", true) } ?: allowed.first()
                                changed.copy(lines = changed.lines.map { line ->
                                    if (allowed.any { it.equals(line.category, true) }) line
                                    else line.copy(category = fallback, suggestedNewCategory = null, confidence = 0f, categoryReason = "Choose a category for this record type", source = CategorySuggestionSource.USER_REVIEW)
                                })
                            }
                        },
                        onRescan = { analysis = null; error = null },
                        modifier = Modifier.weight(1f)
                    )
                    // A new category is asked about as soon as the review opens; Save asks again when it was left open.
                    val pending = InvoiceCategories.pendingCategory(current.lines)
                    var askCategory by remember(pending) { mutableStateOf(true) }
                    if (pending != null && askCategory) NewCategoryDialog(
                        pending, current.lines.filter { it.suggestedNewCategory.equals(pending, true) }.map { it.description }, categories,
                        onLater = { askCategory = false }
                    ) { chosen -> analysis = current.copy(lines = InvoiceCategories.decideCategory(current.lines, pending, chosen)) }
                    error?.let { EditorHint(it, error = true) }
                    HorizontalDivider()
                    Spacer(Modifier.height(10.dp))
                    Button(
                        enabled = current.balancesExactly && current.lines.all { it.amountMinor > 0 && it.category.isNotBlank() } && !current.totalUnconfirmed && current.suggestedRecordType in SAVED_FROM_SCAN,
                        onClick = {
                            // A second tap before the screen changes must not save the invoice twice.
                            if (busy) return@Button
                            if (pending != null) { askCategory = true; return@Button }
                            busy = true
                            val type = if (current.suggestedRecordType == ScannedRecordType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                            val count = onSave(current.merchant, current.date, account, current.lines, type, scanNote, current.transactionMinuteOfDay, current.paymentMethod)
                            if (count == 0) { busy = false; error = "This invoice could not be saved"; return@Button }
                            scope.launch { describePhoto(current); draft.clear(); onSaved() }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp)
                    ) { Text(if (pending != null) "Choose the category for $pending" else "Add ${money(current.totalMinor, currencyCode)}") }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}
