package com.venusta.app

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.venusta.app.data.InvoiceScanMode
import java.io.File
import java.util.UUID

const val AI_RUNTIME_PACKAGE = BuildConfig.NIMBUS_PACKAGE

internal val INVOICE_TRANSCRIPTION_SYSTEM_PROMPT = """
    You are a private receipt transcription engine. Read only the supplied receipt image.
    Return visible receipt text only, with one printed line per output line. Never use Markdown,
    commentary, guesses, categories, JSON, or information that is not visibly printed.
""".trimIndent()

internal const val INVOICE_TRANSCRIPTION_PROMPT = "Read this receipt image. Transcribe every visible line exactly, preserving one receipt line per output line. When the receipt has columns, write every column of a printed row on the same output line, separated by spaces. Do not explain, summarise, categorise, use Markdown, or add text that is not visible."

private val INVOICE_CATEGORIZATION_SYSTEM_PROMPT = """
    You are a private finance document classification engine. Prefer the caller's existing category list.
    When no existing category fits an item, propose a short new one; the user confirms it. Classify the document type using only the caller's allowed values. Return only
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
        maxOutputTokens: Int,
        /** The JSON schema the reply must match. */
        responseSchema: String? = null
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

/**
 * [cutOff] is true when the reply stopped at a length limit, so [text] is not complete. When [text] is a tool call,
 * [moreToolCalls] holds the other calls of the same reply, in the same form: "8 on coffee and 23.50 on groceries"
 * can come as two calls at once.
 */
data class AiInferenceResponse(val text: String, val usage: AiInferenceUsage, val cutOff: Boolean = false, val moreToolCalls: List<String> = emptyList())

interface AiInferenceSession {
    val sessionId: String
    /** The engine's context size for this chat in tokens, or 0 while it is not known. */
    val contextLimit: Int get() = 0
    suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri? = null, onDelta: (String) -> Unit = {}): AiInferenceResponse
    suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit = {}): AiInferenceResponse
    /** Answers every call of one reply, as pairs of call id and result. */
    suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit = {}): AiInferenceResponse =
        results.single().let { (id, result) -> sendToolResultDetailed(id, result, onDelta) }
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
    categorise: (suspend (systemPrompt: String, prompt: String, schema: String) -> String)?,
    onStageDone: (InvoiceScanStage) -> Unit = {}
): InvoiceAnalysis {
    require(rawText.isNotBlank()) { "No readable text was found. Use a sharper photo with the receipt filling the frame." }
    var local = InvoiceIntelligence.parse(rawText, categories, history, currencyCode = currencyCode)
    ocrText?.takeIf { it.isNotBlank() }?.let { text ->
        local = InvoiceIntelligence.crossCheck(local, InvoiceIntelligence.parse(text, categories, history, currencyCode = currencyCode))
    }
    local = InvoiceIntelligence.fitItems(local)
    onStageDone(InvoiceScanStage.PARSING)
    if (categorise != null && local.lines.isNotEmpty()) {
        // A long invoice is matched in parts, so each reply fits its limit and a failed part costs only its own items.
        // Two failures in a row mean the model is gone, not that one reply went wrong.
        var failures = 0
        for ((part, lines) in local.lines.chunked(CATEGORY_PART_ITEMS).withIndex()) {
            if (failures == 2) break
            local = runCatching {
                InvoiceIntelligence.applyLlmResponse(
                    local,
                    categorise(
                        INVOICE_CATEGORIZATION_SYSTEM_PROMPT,
                        InvoiceIntelligence.categoryPrompt(local.merchant, lines, categories, history, userGuidance, if (part == 0) local.rawText else "",
                            local.lines.mapNotNull { it.suggestedNewCategory }.distinct()),
                        InvoiceIntelligence.categorySchema(lines.size, categories, document = part == 0)
                    ),
                    categories, firstIndex = part * CATEGORY_PART_ITEMS
                ).also { failures = 0 }
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                failures++
                local.copy(warnings = local.warnings + "The separate AI runtime was unavailable (${friendlyRuntimeError(error)}). Safe existing-category matches were kept for review.")
            }
        }
        local = local.copy(warnings = local.warnings.distinct())
    }
    onStageDone(InvoiceScanStage.CATEGORISING)
    return local
}

/** Items matched in one request; their assignments fit well inside the reply limit. */
private const val CATEGORY_PART_ITEMS = 20

class OnDeviceInvoiceScanner(
    private val context: Context,
    private val runtime: InvoiceAiGateway = AiRuntimeClient(context)
) {
    private val reader = InvoiceImageReader(context)

    suspend fun scan(
        uri: Uri,
        categories: List<String>,
        history: List<CategoryHistoryExample>,
        mode: InvoiceScanMode = InvoiceScanMode.ENHANCED_OCR,
        userGuidance: String = "",
        currencyCode: String? = null,
        onProgress: (InvoiceScanProgress) -> Unit = {}
    ): Result<InvoiceAnalysis> = runCatching {
        val completed = linkedSetOf<InvoiceScanStage>()
        var fallback: String? = null
        var ocrText: String? = null
        fun progress(stage: InvoiceScanStage, detail: String) = onProgress(InvoiceScanProgress(stage, detail, completed.toSet(), fallback))
        progress(InvoiceScanStage.PREPARING, "Checking orientation, size, and local access")
        val vision = mode == InvoiceScanMode.LOCAL_VISION_AI
        if (vision) require(runtime.isInstalled()) { "Install Nimbus AI and activate a vision model, or select Enhanced OCR in Settings." }
        else {
            completed += InvoiceScanStage.PREPARING
            progress(InvoiceScanStage.READING_IMAGE, "First pass finds the text and turns the image upright")
        }
        // The bundled text recognition always reads first: it turns the image upright for the vision model, and it is
        // the independent second read that catches a digit the model misread.
        fun rank(text: String) = InvoiceIntelligence.readRank(InvoiceIntelligence.parse(text, categories, currencyCode = currencyCode))
        val reading = reader.read(uri) {
            if (!vision) {
                completed += InvoiceScanStage.READING_IMAGE
                progress(InvoiceScanStage.IMPROVING_OCR, "Second pass increases contrast for faint receipt printing")
            }
        }
        fun ocrRead() = reading.texts.maxWith(
            compareBy<String>(::rank).thenBy(::invoiceOcrQuality)
        )
        fun keepOcr(reason: String?): String {
            fallback = reason
            completed += listOf(InvoiceScanStage.PREPARING, InvoiceScanStage.READING_IMAGE, InvoiceScanStage.IMPROVING_OCR)
            return ocrRead()
        }
        val upright = reading.upright
        val rawText = when {
            !vision -> keepOcr(null)
            upright == null -> keepOcr("A PDF with several pages is read with Enhanced OCR.")
            else -> {
                completed += InvoiceScanStage.PREPARING
                progress(InvoiceScanStage.CONNECTING_AI, "Opening the private connection to Nimbus AI")
                completed += InvoiceScanStage.CONNECTING_AI
                progress(InvoiceScanStage.AI_READING, "The active vision model is transcribing the receipt")
                var shared: File? = null
                try {
                    shared = reader.jpeg(upright)
                    runtime.generate(
                        systemPrompt = INVOICE_TRANSCRIPTION_SYSTEM_PROMPT,
                        prompt = INVOICE_TRANSCRIPTION_PROMPT,
                        imageUri = FileProvider.getUriForFile(context, "${context.packageName}.files", shared),
                        maxOutputTokens = 2048
                    ).also {
                        require(it.isNotBlank()) { "The model returned no text" }
                        completed += InvoiceScanStage.AI_READING
                        ocrText = ocrRead()
                    }
                } catch (error: Throwable) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    keepOcr("Vision AI was unavailable (${friendlyRuntimeError(error)}). Enhanced OCR completed the scan instead.")
                } finally { shared?.delete() }
            }
        }
        upright?.recycle()
        progress(InvoiceScanStage.PARSING, "Separating line items from totals, tax, date, and merchant")
        val categorise: (suspend (String, String, String) -> String)? = if (runtime.isInstalled()) {
            { system, prompt, schema -> runtime.generate(systemPrompt = system, prompt = prompt, maxOutputTokens = 1400, responseSchema = schema) }
        } else null
        var local = analyseInvoiceText(rawText, ocrText, categories, history, currencyCode, userGuidance, categorise) { stage ->
            completed += stage
            if (stage == InvoiceScanStage.PARSING) progress(InvoiceScanStage.CATEGORISING,
                if (categorise != null) "The local model is matching existing categories and classifying the document" else "Safe rules are matching your existing categories")
        }
        progress(InvoiceScanStage.VALIDATING, "Comparing recognised items with the printed invoice total")
        fallback?.let { message -> local = local.copy(warnings = local.warnings + message) }
        if (reading.pageCount > reading.pagesRead) {
            local = local.copy(warnings = local.warnings + "Only the first ${reading.pagesRead - 1} pages and the last of ${reading.pageCount} were read. Items on the other pages are missing.")
        }
        completed += InvoiceScanStage.VALIDATING
        progress(InvoiceScanStage.READY, "Nothing is saved until you confirm the reviewed entries")
        local
    }
}

private fun friendlyRuntimeError(error: Throwable): String = when (error) {
    is com.nimbus.ai.sdk.NimbusException -> nimbusErrorText(error.error).removeSuffix(".")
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
