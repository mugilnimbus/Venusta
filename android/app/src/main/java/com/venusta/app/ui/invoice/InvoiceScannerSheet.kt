package com.venusta.app.ui.invoice

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.venusta.app.ai.AiRuntimeClient
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.TransactionType
import com.venusta.app.data.incomeCategories
import com.venusta.app.invoice.CategoryHistoryExample
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.invoice.InvoiceScanProgress
import com.venusta.app.invoice.InvoiceScanStage
import com.venusta.app.invoice.OnDeviceInvoiceScanner
import com.venusta.app.invoice.ScannedRecordType
import com.venusta.app.ui.EntryEditorHeader
import com.venusta.app.ui.KeepScreenOn
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.readAttachment
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceScannerSheet(
    currencyCode: String,
    categories: List<String>,
    history: List<CategoryHistoryExample>,
    accounts: List<FinancialAccount>,
    scanMode: InvoiceScanMode,
    onDismiss: () -> Unit,
    onSave: (merchant: String, date: LocalDate, account: String, lines: List<InvoiceLineCandidate>, attachment: EntryAttachment?, type: TransactionType, scanNote: String, minuteOfDay: Int?, paymentMethod: String) -> Int,
    /** Called with the number of saved entries and a warning the user must still see, such as a failed attachment. */
    onSaved: (Int, String?) -> Unit,
    incomeCategories: List<String> = emptyList(),
    /** An invoice the assistant already read; the sheet opens on its review. */
    initialUri: Uri? = null,
    initialAnalysis: InvoiceAnalysis? = null,
    initialAccount: String? = null
) {
    val draft = rememberEntryDraft(if (initialAnalysis != null) "assistant-invoice" else "invoice")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember(context) { OnDeviceInvoiceScanner(context.applicationContext) }
    val runtimeAvailable = remember { AiRuntimeClient(context.applicationContext).isInstalled() }
    var sourceUri by draft.remember("sourceUri") { mutableStateOf<Uri?>(null) }
    var cameraUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Uri?>(null) }
    var analysis by draft.remember("analysis") { mutableStateOf<InvoiceAnalysis?>(null) }
    var account by draft.remember("account") { mutableStateOf(initialAccount ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    LaunchedEffect(initialAnalysis) {
        if (initialAnalysis != null) { analysis = initialAnalysis; sourceUri = initialUri }
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attachmentWarning by draft.remember("attachmentWarning") { mutableStateOf<String?>(null) }
    var scanNote by draft.remember("scanNote") { mutableStateOf("") }
    var progress by remember { mutableStateOf(InvoiceScanProgress(InvoiceScanStage.PREPARING, "Waiting to start")) }

    fun scan(uri: Uri) {
        draft.forgetFields("review:")
        sourceUri = uri
        busy = true
        error = null
        analysis = null
        scope.launch {
            scanner.scan(uri, categories, history, scanMode, scanNote, currencyCode = currencyCode) { progress = it }
                .onSuccess { analysis = it }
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
            EntryEditorHeader("Scan invoice", draft, false, onDismiss, enabled = !busy)
            when {
                busy -> InvoiceProgressTimeline(progress, scanMode, Modifier.fillMaxWidth().weight(1f))
                analysis == null -> InvoiceSourceChooser(
                    modelAvailable = runtimeAvailable,
                    scanMode = scanMode,
                    error = error,
                    scanNote = scanNote,
                    onScanNote = { scanNote = it.take(1_500) },
                    onCamera = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                        else cameraPermission.launch(Manifest.permission.CAMERA)
                    },
                    onGallery = { gallery.launch(arrayOf("image/*", "application/pdf")) }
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
                        attachmentWarning = attachmentWarning,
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
                        onRescan = { analysis = null; sourceUri = null; error = null },
                        modifier = Modifier.weight(1f)
                    )
                    // A new category is asked about as soon as the review opens; Save asks again when it was left open.
                    val pending = InvoiceCategories.pendingCategory(current.lines)
                    var askCategory by remember(pending) { mutableStateOf(true) }
                    if (pending != null && askCategory) NewCategoryDialog(
                        pending, current.lines.filter { it.suggestedNewCategory.equals(pending, true) }.map { it.description }, categories,
                        onLater = { askCategory = false }
                    ) { chosen -> analysis = current.copy(lines = InvoiceCategories.decideCategory(current.lines, pending, chosen)) }
                    HorizontalDivider()
                    Spacer(Modifier.height(10.dp))
                    Button(
                        enabled = current.balancesExactly && current.lines.isNotEmpty() && current.lines.all { it.amountMinor > 0 && it.category.isNotBlank() } && !current.totalUnconfirmed &&
                            current.suggestedRecordType in setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME),
                        onClick = {
                            // A second tap before the screen changes must not save the invoice twice.
                            if (busy) return@Button
                            if (pending != null) { askCategory = true; return@Button }
                            val uri = sourceUri
                            busy = true
                            scope.launch {
                                var warning: String? = null
                                val attachment = if (uri == null) null else readAttachment(context, uri)
                                    .onFailure { warning = "Saved, but the image was not attached: ${it.message}" }
                                    .getOrNull()
                                val type = if (current.suggestedRecordType == ScannedRecordType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                                val count = onSave(current.merchant, current.date, account, current.lines, attachment, type, scanNote, current.transactionMinuteOfDay, current.paymentMethod)
                                busy = false
                                if (count > 0) { draft.clear(); onSaved(count, warning) } else error = "The reviewed invoice could not be saved"
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp)
                    ) {
                        Icon(Icons.Default.CheckCircle, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (pending != null) "Choose the category for $pending" else if (current.suggestedRecordType in setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME)) "Save one itemized ${current.suggestedRecordType.label.lowercase()}" else "Choose Expense or Income to save")
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}
