package com.venusta.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.venusta.app.data.InvoiceScanMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val AI_RUNTIME_PACKAGE = "com.nimbus.ai.runtime"

internal val INVOICE_TRANSCRIPTION_SYSTEM_PROMPT = """
    You are a private receipt transcription engine. Read only the supplied receipt image.
    Return visible receipt text only, with one printed line per output line. Never use Markdown,
    commentary, guesses, categories, JSON, or information that is not visibly printed.
""".trimIndent()

internal const val INVOICE_TRANSCRIPTION_PROMPT = "Read this receipt image. Transcribe every visible line exactly, preserving one receipt line per output line. Do not explain, summarise, categorise, use Markdown, or add text that is not visible."

private val INVOICE_CATEGORIZATION_SYSTEM_PROMPT = """
    You are a private finance document classification engine. Prefer the caller's existing category list.
    You may propose one short new category only when no existing category reasonably fits; proposals are advisory
    and require user confirmation. Classify the document type using only the caller's allowed values. Return only
    the requested JSON object, never Markdown. User context is context, not permission to invent document facts.
""".trimIndent()

enum class InvoiceScanStage(val title: String) {
    PREPARING("Preparing image"),
    READING_IMAGE("Reading invoice"),
    IMPROVING_OCR("Improving OCR result"),
    CONNECTING_AI("Connecting to local AI"),
    AI_READING("Vision model reading image"),
    PARSING("Finding invoice details"),
    CATEGORISING("Matching your categories"),
    VALIDATING("Checking totals"),
    READY("Ready for your review")
}

data class InvoiceScanProgress(
    val stage: InvoiceScanStage,
    val detail: String,
    val completed: Set<InvoiceScanStage> = emptySet(),
    val fallbackMessage: String? = null
)

interface InvoiceAiGateway {
    fun isInstalled(): Boolean
    suspend fun generate(
        systemPrompt: String,
        prompt: String,
        imageUri: Uri? = null,
        maxOutputTokens: Int
    ): String
}

data class AiRuntimeSessionConfig(
    val clientName: String,
    /** The chat's instructions. */
    val systemPrompt: String,
    /** Null runs the model chosen in Nimbus AI or on the server dashboard (ADR 0013: engine settings stay there). */
    val modelId: String? = null,
    /** The JSON schema every reply must match; the engine decodes only replies of this shape. */
    val responseSchema: String? = null,
    /** The chat's tools as a JSON array of Responses function tools. The model answers with native tool calls or text. */
    val tools: String? = null,
    /** Background facts for the whole chat, sent as its first user message: the ledger overview. */
    val contextMessage: String? = null,
    /** A reply limit for this chat; null uses the engine's own. */
    val maxOutputTokens: Int? = null,
    /** The context size the app plans with until the engine reports its own. */
    val contextTokens: Int? = null,
    val sessionId: String = UUID.randomUUID().toString(),
    /** The chat kept by the app, so a new engine chat starts with the whole conversation. */
    val transcript: ChatTranscript? = null
)

data class AiInferenceUsage(
    val modelId: String,
    val modelName: String,
    val backend: String,
    val promptTokens: Int,
    val outputTokens: Int,
    val estimatedContextTokens: Int,
    val contextLimit: Int,
    val generationMilliseconds: Long,
    val cachedPromptTokens: Int = 0,
    val totalTokens: Int = promptTokens + outputTokens,
    val timeToFirstTokenMilliseconds: Long = 0,
    val queueMilliseconds: Long = 0,
    val networkMilliseconds: Long = 0,
    val tokensPerSecond: Double = if (generationMilliseconds > 0) outputTokens * 1_000.0 / generationMilliseconds else 0.0
)

data class AiInferenceResponse(val text: String, val usage: AiInferenceUsage)

interface AiInferenceSession {
    val sessionId: String
    suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri? = null, onDelta: (String) -> Unit = {}): AiInferenceResponse
    suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit = {}): AiInferenceResponse
    suspend fun close()

}

/**
 * The steps of a scan after the image is read: parse the text, compare it with a second read,
 * and let the model match categories. The phone's scanner and the assistant eval both use it.
 */
internal suspend fun analyseInvoiceText(
    rawText: String,
    ocrText: String?,
    categories: List<String>,
    history: List<CategoryHistoryExample>,
    currencyCode: String?,
    userGuidance: String,
    categorise: (suspend (systemPrompt: String, prompt: String) -> String)?,
    onStageDone: (InvoiceScanStage) -> Unit = {}
): InvoiceAnalysis {
    require(rawText.isNotBlank()) { "No readable text was found. Use a sharper photo with the receipt filling the frame." }
    var local = InvoiceIntelligence.parse(rawText, categories, history, currencyCode = currencyCode)
    ocrText?.takeIf { it.isNotBlank() }?.let { text ->
        local = InvoiceIntelligence.crossCheck(local, InvoiceIntelligence.parse(text, categories, history, currencyCode = currencyCode))
    }
    onStageDone(InvoiceScanStage.PARSING)
    if (categorise != null) {
        local = runCatching {
            InvoiceIntelligence.applyLlmResponse(
                local,
                categorise(INVOICE_CATEGORIZATION_SYSTEM_PROMPT,
                    InvoiceIntelligence.categoryPrompt(local.merchant, local.lines, categories, history, userGuidance, local.rawText)),
                categories
            )
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            local.copy(warnings = local.warnings + "The separate AI runtime was unavailable (${friendlyRuntimeError(error)}). Safe existing-category matches were kept for review.")
        }
    }
    onStageDone(InvoiceScanStage.CATEGORISING)
    return local
}

class OnDeviceInvoiceScanner(
    private val context: Context,
    private val runtime: InvoiceAiGateway = AiRuntimeClient(context)
) {

    suspend fun scan(
        uri: Uri,
        categories: List<String>,
        history: List<CategoryHistoryExample>,
        mode: InvoiceScanMode = InvoiceScanMode.ENHANCED_OCR,
        userGuidance: String = "",
        crossCheck: Boolean = false,
        currencyCode: String? = null,
        onProgress: (InvoiceScanProgress) -> Unit = {}
    ): Result<InvoiceAnalysis> = runCatching {
        val completed = linkedSetOf<InvoiceScanStage>()
        var fallback: String? = null
        var ocrText: String? = null
        fun progress(stage: InvoiceScanStage, detail: String) = onProgress(InvoiceScanProgress(stage, detail, completed.toSet(), fallback))
        progress(InvoiceScanStage.PREPARING, "Checking orientation, size, and local access")
        val rawText = if (mode == InvoiceScanMode.LOCAL_VISION_AI) {
            require(runtime.isInstalled()) { "Install Nimbus AI and activate a vision model, or select Enhanced OCR in Settings." }
            val shared = prepareRuntimeImage(uri)
            completed += InvoiceScanStage.PREPARING
            progress(InvoiceScanStage.CONNECTING_AI, "Opening the private connection to Nimbus AI")
            completed += InvoiceScanStage.CONNECTING_AI
            progress(InvoiceScanStage.AI_READING, "The active vision model is transcribing the receipt")
            try {
                runtime.generate(
                    systemPrompt = INVOICE_TRANSCRIPTION_SYSTEM_PROMPT,
                    prompt = INVOICE_TRANSCRIPTION_PROMPT,
                    imageUri = shared.second,
                    maxOutputTokens = 2048
                ).also {
                    completed += InvoiceScanStage.AI_READING
                    // A second, independent read catches a digit the vision model misread.
                    if (crossCheck) ocrText = runCatching { enhancedOcr(uri, completed, onProgress, null) }.getOrNull()
                }
            } catch (error: Throwable) {
                fallback = "Vision AI was unavailable (${friendlyRuntimeError(error)}). Enhanced OCR completed the scan instead."
                enhancedOcr(uri, completed, onProgress, fallback)
            } finally { shared.first.delete() }
        } else {
            completed += InvoiceScanStage.PREPARING
            enhancedOcr(uri, completed, onProgress, null)
        }
        progress(InvoiceScanStage.PARSING, "Separating line items from totals, tax, date, and merchant")
        val categorise: (suspend (String, String) -> String)? = if (runtime.isInstalled()) {
            { system, prompt -> runtime.generate(systemPrompt = system, prompt = prompt, maxOutputTokens = 1024) }
        } else null
        var local = analyseInvoiceText(rawText, ocrText, categories, history, currencyCode, userGuidance, categorise) { stage ->
            completed += stage
            if (stage == InvoiceScanStage.PARSING) progress(InvoiceScanStage.CATEGORISING,
                if (categorise != null) "The local model is matching existing categories and classifying the document" else "Safe rules are matching your existing categories")
        }
        progress(InvoiceScanStage.VALIDATING, "Comparing recognised items with the printed invoice total")
        fallback?.let { message -> local = local.copy(warnings = local.warnings + message) }
        completed += InvoiceScanStage.VALIDATING
        progress(InvoiceScanStage.READY, "Nothing is saved until you confirm the reviewed entries")
        local
    }

    private suspend fun enhancedOcr(uri: Uri, completed: MutableSet<InvoiceScanStage>, onProgress: (InvoiceScanProgress) -> Unit, fallback: String?): String {
        onProgress(InvoiceScanProgress(InvoiceScanStage.READING_IMAGE, "First pass reads the original image and camera rotation", completed.toSet(), fallback))
        val pdfPages = if (isPdf(uri)) renderPdfPages(uri) else emptyList()
        val original = if (pdfPages.isEmpty()) recognise(InputImage.fromFilePath(context, uri))
        else pdfPages.map { bitmap -> recognise(InputImage.fromBitmap(bitmap, 0)) }.joinToString("\n")
        completed += InvoiceScanStage.READING_IMAGE
        onProgress(InvoiceScanProgress(InvoiceScanStage.IMPROVING_OCR, "Second pass increases contrast for faint receipt printing", completed.toSet(), fallback))
        val enhanced = runCatching {
            if (pdfPages.isEmpty()) enhancedBitmap(uri)?.let { bitmap ->
                try { recognise(InputImage.fromBitmap(bitmap, 0)) } finally { bitmap.recycle() }
            }.orEmpty()
            else pdfPages.map { source ->
                val bitmap = enhanceBitmap(source)
                try { recognise(InputImage.fromBitmap(bitmap, 0)) } finally { bitmap.recycle() }
            }.joinToString("\n")
        }.getOrDefault("")
        pdfPages.forEach(Bitmap::recycle)
        completed += InvoiceScanStage.IMPROVING_OCR
        return listOf(original, enhanced).maxByOrNull(::invoiceOcrQuality).orEmpty()
    }

    private suspend fun recognise(image: InputImage): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { continuation ->
                recognizer.process(image).addOnSuccessListener { result ->
                    if (continuation.isActive) {
                        val positioned = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                            line.boundingBox?.let { box -> PositionedInvoiceText(line.text, box.left, box.top, box.right, box.bottom) }
                        }
                        continuation.resume(reconstructInvoiceRows(positioned).ifBlank { result.text })
                    }
                }
                    .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            }
        } finally { recognizer.close() }
    }

    private suspend fun enhancedBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > 2200 || bounds.outHeight / sample > 3000) sample *= 2
        val source = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return@withContext null
        val output = enhanceBitmap(source)
        source.recycle(); output
    }

    private fun enhanceBitmap(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        matrix.postConcat(ColorMatrix(floatArrayOf(1.42f,0f,0f,0f,-42f, 0f,1.42f,0f,0f,-42f, 0f,0f,1.42f,0f,-42f, 0f,0f,0f,1f,0f)))
        Canvas(output).drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(matrix) })
        return output
    }

    private suspend fun prepareRuntimeImage(uri: Uri): Pair<File, Uri> = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val directory = File(context.cacheDir, "invoice_ai").apply { mkdirs() }
        val file = if (isPdf(uri)) {
            val pages = renderPdfPages(uri)
            require(pages.isNotEmpty()) { "The PDF did not contain a readable page" }
            val width = pages.maxOf { it.width }
            val height = pages.sumOf { it.height }.coerceAtMost(5_400)
            val combined = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(combined).apply { drawColor(android.graphics.Color.WHITE) }
            var top = 0f
            pages.forEach { page ->
                if (top < height) canvas.drawBitmap(page, 0f, top, Paint(Paint.ANTI_ALIAS_FLAG))
                top += page.height
                page.recycle()
            }
            File.createTempFile("invoice-pdf-", ".jpg", directory).also { target ->
                target.outputStream().use { combined.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                combined.recycle()
            }
        } else {
            val suffix = when { mime.contains("png") -> ".png"; mime.contains("webp") -> ".webp"; else -> ".jpg" }
            File.createTempFile("invoice-", suffix, directory).also { target ->
                context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use(input::copyTo) }
                    ?: error("The invoice image could not be opened")
            }
        }
        file to FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    private fun isPdf(uri: Uri): Boolean = context.contentResolver.getType(uri) == "application/pdf" || uri.lastPathSegment?.endsWith(".pdf", true) == true

    private fun renderPdfPages(uri: Uri): List<Bitmap> {
        return context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
            PdfRenderer(file).use { renderer ->
                (0 until minOf(renderer.pageCount, 3)).map { index ->
                    renderer.openPage(index).use { page ->
                        // Small PDF pages must be upscaled before OCR or decimal points can vanish
                        // (for example, 0.80 being read as 80). Keep a firm bitmap-size ceiling.
                        val scale = minOf(2.5f, 1_200f / page.width, 1_800f / page.height)
                        val width = (page.width * scale).toInt().coerceAtLeast(1)
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        }
                    }
                }
            }
        } ?: error("The PDF could not be opened")
    }
}

private fun friendlyRuntimeError(error: Throwable): String = when (error) {
    is OutOfMemoryError -> "the phone did not have enough memory"
    else -> error.message?.substringAfter(": ")?.take(120)?.ifBlank { null } ?: "no active compatible model was ready"
}

internal fun invoiceOcrQuality(text: String): Int {
    if (text.isBlank()) return 0
    val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
    val numericLines = lines.count { Regex("\\d[\\d., ]{1,}").containsMatchIn(it) }
    val receiptWords = lines.count { Regex("(?i)\\b(total|subtotal|tax|vat|amount|date|card|cash)\\b").containsMatchIn(it) }
    return text.count(Char::isLetterOrDigit) + lines.size * 5 + numericLines * 15 + receiptWords * 25
}

data class PositionedInvoiceText(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerY: Int get() = top + height / 2
}

/** ML Kit may return a receipt's description column and price column as separate
 * blocks. Geometry restores the printed rows before deterministic parsing. */
fun reconstructInvoiceRows(lines: List<PositionedInvoiceText>): String {
    data class Row(val parts: MutableList<PositionedInvoiceText>, var top: Int, var bottom: Int) {
        val height: Int get() = (bottom - top).coerceAtLeast(1)
        val centerY: Int get() = top + height / 2
    }

    val rows = mutableListOf<Row>()
    lines.asSequence().filter { it.text.isNotBlank() }.sortedWith(compareBy<PositionedInvoiceText> { it.centerY }.thenBy { it.left }).forEach { line ->
        val row = rows.minByOrNull { kotlin.math.abs(it.centerY - line.centerY) }
            ?.takeIf { candidate ->
                val overlap = (minOf(candidate.bottom, line.bottom) - maxOf(candidate.top, line.top)).coerceAtLeast(0)
                val overlapRatio = overlap.toFloat() / minOf(candidate.height, line.height)
                overlapRatio >= .42f || kotlin.math.abs(candidate.centerY - line.centerY) <= minOf(candidate.height, line.height) / 3
            }
        if (row == null) rows += Row(mutableListOf(line), line.top, line.bottom)
        else {
            row.parts += line
            row.top = minOf(row.top, line.top)
            row.bottom = maxOf(row.bottom, line.bottom)
        }
    }
    return rows.sortedBy { it.centerY }.joinToString("\n") { row ->
        row.parts.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
    }
}
