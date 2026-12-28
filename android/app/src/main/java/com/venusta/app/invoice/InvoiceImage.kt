package com.venusta.app.invoice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The most PDF pages one scan reads. */
internal const val MAX_INVOICE_PDF_PAGES = 100
/** Photos are reduced to about this short side: enough for small print, and a 200 MP photo still fits in memory. */
private const val MAX_SHORT_SIDE = 2_200
/** The copy that stays on the phone: small on disk, and its text is still easy to read. */
private const val KEPT_SHORT_SIDE = 1_200
/** Text recognition shrinks its input, so a receipt taller than this many widths is read in pieces. */
private const val TALL_RATIO = 2.5f
/** Below this angle the rows line up well enough. */
private const val LEVEL_DEGREES = .7f

/** An invoice as the phone read it: one text per pass, and the upright image when there is a single page. */
internal class InvoiceReading(val texts: List<String>, val upright: Bitmap?, val pagesRead: Int, val pageCount: Int)

/** The pages one scan reads. A long PDF keeps its last page, because that is where the total is printed. */
internal fun invoicePages(pageCount: Int): List<Int> =
    if (pageCount <= MAX_INVOICE_PDF_PAGES) (0 until pageCount).toList()
    else (0 until MAX_INVOICE_PDF_PAGES - 1).toList() + (pageCount - 1)

/** One line of recognised text, its box and its direction. */
internal class ReadLine(val text: PositionedInvoiceText, val degrees: Float, val length: Float)

/**
 * The direction the text runs in, from -180 to 180 degrees; 0 is upright. Longer lines count more, and a few
 * lines read in another direction do not move the result.
 */
internal fun textDirection(lines: List<ReadLine>): Float {
    if (lines.isEmpty()) return 0f
    fun mean(of: List<ReadLine>): Float {
        val x = of.sumOf { cos(Math.toRadians(it.degrees.toDouble())) * it.length }
        val y = of.sumOf { sin(Math.toRadians(it.degrees.toDouble())) * it.length }
        return Math.toDegrees(atan2(y, x)).toFloat()
    }
    fun apart(a: Float, b: Float) = abs(((a - b + 540f) % 360f) - 180f)
    val main = lines.maxBy { line -> lines.filter { apart(it.degrees, line.degrees) < 10f }.sumOf { it.length.toDouble() } }
    return mean(lines.filter { apart(it.degrees, main.degrees) < 10f })
}

/** The tops of the pieces a tall image is read in; neighbours overlap so that every line is whole in one of them. */
internal fun tileTops(height: Int, tile: Int, overlap: Int): List<Int> =
    if (height <= tile) listOf(0) else buildList {
        var top = 0
        while (top + tile < height) { add(top); top += tile - overlap }
        add(height - tile)
    }

/** Reads invoice photos and PDFs with the bundled text recognition, whatever way up they are. */
internal class InvoiceImageReader(private val context: Context) {

    suspend fun read(uri: Uri, onSecondPass: () -> Unit = {}): InvoiceReading {
        if (!isPdf(uri)) {
            val (texts, upright) = readPage(loadPhoto(uri), onSecondPass)
            return InvoiceReading(texts, upright, 1, 1)
        }
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("The PDF could not be opened")
        return descriptor.use { file ->
            PdfRenderer(file).use { renderer ->
                require(renderer.pageCount > 0) { "The PDF did not contain a readable page" }
                val pages = invoicePages(renderer.pageCount)
                val passes = mutableListOf<List<String>>()
                var only: Bitmap? = null
                // One page at a time, so a long PDF needs no more memory than a short one.
                for (index in pages) {
                    val (texts, upright) = readPage(withContext(Dispatchers.Default) { renderPage(renderer, index) }, onSecondPass)
                    passes += texts
                    if (pages.size == 1) only = upright else upright.recycle()
                }
                InvoiceReading(passes.first().indices.map { pass -> passes.joinToString("\n") { it[pass] } }, only, pages.size, renderer.pageCount)
            }
        }
    }

    /** Both passes over one page, and the page turned upright. */
    private suspend fun readPage(page: Bitmap, onSecondPass: () -> Unit): Pair<List<String>, Bitmap> {
        val first = recognise(page, 0)
        val degrees = textDirection(first)
        val upright = if (abs(degrees) < LEVEL_DEGREES) page else withContext(Dispatchers.Default) { turn(page, -degrees) }.also { page.recycle() }
        val tall = upright.height > upright.width * TALL_RATIO
        val plain = if (upright === page && !tall) first else recogniseWhole(upright)
        onSecondPass()
        val contrast = withContext(Dispatchers.Default) { increaseContrast(upright) }
        val enhanced = try { runCatching { recogniseWhole(contrast) }.getOrDefault(emptyList()) } finally { contrast.recycle() }
        return listOf(plain, enhanced).map { lines -> reconstructInvoiceRows(lines.map { it.text }) } to upright
    }

    private suspend fun recogniseWhole(page: Bitmap): List<ReadLine> {
        if (page.height <= page.width * TALL_RATIO) return recognise(page, 0)
        val tile = (page.width * 1.4f).toInt()
        val overlap = tile / 6
        val tops = tileTops(page.height, tile, overlap)
        return tops.flatMapIndexed { index, top ->
            val piece = Bitmap.createBitmap(page, 0, top, page.width, tile)
            // Each line belongs to one piece: the one in which it is further from the edge.
            val from = if (index == 0) 0 else (tops[index - 1] + tile + top) / 2
            val until = if (index == tops.lastIndex) page.height else (top + tile + tops[index + 1]) / 2
            try { recognise(piece, top).filter { it.text.centerY in from until until } } finally { if (piece !== page) piece.recycle() }
        }
    }

    private suspend fun recognise(bitmap: Bitmap, top: Int): List<ReadLine> {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { continuation ->
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { result ->
                        if (continuation.isActive) continuation.resume(result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                            val box = line.boundingBox ?: return@mapNotNull null
                            val corners = line.cornerPoints
                            val across = (corners?.getOrNull(1)?.x ?: box.right) - (corners?.getOrNull(0)?.x ?: box.left).toFloat()
                            val down = (corners?.getOrNull(1)?.y ?: 0) - (corners?.getOrNull(0)?.y ?: 0).toFloat()
                            ReadLine(
                                PositionedInvoiceText(line.text, box.left, box.top + top, box.right, box.bottom + top),
                                Math.toDegrees(atan2(down, across).toDouble()).toFloat(), hypot(across, down)
                            )
                        })
                    }
                    .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            }
        } finally { recognizer.close() }
    }

    private suspend fun loadPhoto(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SHORT_SIDE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?.let(::limitShortSide) ?: error("The invoice image could not be opened")
        val degrees = runCatching {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        if (degrees == 0f) decoded else turn(decoded, degrees).also { decoded.recycle() }
    }

    /** Sampling only halves the size; this takes the rest off. */
    private fun limitShortSide(photo: Bitmap, shortSide: Int = MAX_SHORT_SIDE): Bitmap {
        val scale = shortSide.toFloat() / minOf(photo.width, photo.height)
        if (scale >= 1f) return photo
        return Bitmap.createScaledBitmap(photo, (photo.width * scale).toInt(), (photo.height * scale).toInt(), true).also { if (it !== photo) photo.recycle() }
    }

    /** Turns the image clockwise; the corners that open up are white. */
    private fun turn(source: Bitmap, degrees: Float): Bitmap {
        val radians = Math.toRadians(degrees.toDouble())
        val width = (abs(source.width * cos(radians)) + abs(source.height * sin(radians))).toInt().coerceAtLeast(1)
        val height = (abs(source.width * sin(radians)) + abs(source.height * cos(radians))).toInt().coerceAtLeast(1)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { output ->
            output.eraseColor(Color.WHITE)
            Canvas(output).drawBitmap(source, Matrix().apply {
                postTranslate(-source.width / 2f, -source.height / 2f)
                postRotate(degrees)
                postTranslate(width / 2f, height / 2f)
            }, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
    }

    private fun increaseContrast(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        matrix.postConcat(ColorMatrix(floatArrayOf(1.42f,0f,0f,0f,-42f, 0f,1.42f,0f,0f,-42f, 0f,0f,1.42f,0f,-42f, 0f,0f,0f,1f,0f)))
        Canvas(output).drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(matrix) })
        return output
    }

    private fun isPdf(uri: Uri): Boolean = context.contentResolver.getType(uri) == "application/pdf" || uri.lastPathSegment?.endsWith(".pdf", true) == true

    private fun renderPage(renderer: PdfRenderer, index: Int): Bitmap = renderer.openPage(index).use { page ->
        // Small PDF pages must be upscaled before OCR or decimal points can vanish
        // (for example, 0.80 being read as 80). Keep a firm bitmap-size ceiling.
        val scale = minOf(2.5f, 1_200f / page.width, 1_800f / page.height)
        val width = (page.width * scale).toInt().coerceAtLeast(1)
        val height = (page.height * scale).toInt().coerceAtLeast(1)
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        }
    }

    /** The photo with its short side reduced, as a JPEG. */
    suspend fun smallerCopy(uri: Uri): ByteArray = jpegBytes(loadPhoto(uri))

    /** A readable copy for the photo history: a photo with a short side of about 1200 pixels, or the first page of a PDF. */
    suspend fun keptCopy(uri: Uri): ByteArray = jpegBytes(if (isPdf(uri)) firstPage(uri) else limitShortSide(loadPhoto(uri), KEPT_SHORT_SIDE))

    private suspend fun firstPage(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("The PDF could not be opened")
        descriptor.use { file -> PdfRenderer(file).use { renderPage(it, 0) } }
    }

    private suspend fun jpegBytes(photo: Bitmap): ByteArray = withContext(Dispatchers.Default) {
        java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }.also { photo.recycle() }

    /** The upright image as a small JPEG for the vision model, which reads the pixels as they are. */
    suspend fun jpeg(upright: Bitmap): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "invoice_ai").apply { mkdirs() }
        File.createTempFile("invoice-", ".jpg", directory).also { file ->
            file.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
    }
}
