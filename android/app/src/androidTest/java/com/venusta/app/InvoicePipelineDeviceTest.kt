package com.venusta.app

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.ai.AiRuntimeClient
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.invoice.INVOICE_TRANSCRIPTION_PROMPT
import com.venusta.app.invoice.INVOICE_TRANSCRIPTION_SYSTEM_PROMPT
import com.venusta.app.invoice.InvoiceAiGateway
import com.venusta.app.invoice.InvoiceParser
import com.venusta.app.invoice.OnDeviceInvoiceScanner
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvoicePipelineDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sampleReceiptIsReadByBundledOcrAndBalancesExactly() = runBlocking {
        val image = copyFixture("invoices/venusta-test-market-receipt.png", File(context.cacheDir, "ocr-fixture.png"))
        val scanner = OnDeviceInvoiceScanner(context, OfflineInvoiceAi)

        val analysis = withTimeout(90_000) {
            scanner.scan(
                Uri.fromFile(image),
                listOf("Food", "Transport", "Shopping", "Other"),
                emptyList(),
                InvoiceScanMode.ENHANCED_OCR
            ).getOrThrow()
        }

        assertTrue(analysis.merchant, analysis.merchant.contains("NIMBUS TEST MARKET", ignoreCase = true))
        assertEquals(LocalDate.of(2026, 8, 25), analysis.date)
        assertEquals(1_760L, analysis.totalMinor)
        assertEquals(1_760L, analysis.allocatedMinor)
        assertTrue("Image analysis did not balance: $analysis", analysis.balancesExactly)
        assertTrue(analysis.lines.any { it.description.contains("Milk", ignoreCase = true) && it.amountMinor == 240L })
        assertTrue(analysis.lines.any { it.description.contains("Bus", ignoreCase = true) && it.amountMinor == 350L })
    }

    @Test
    fun samplePdfIsRenderedLocallyAndBalancesExactly() = runBlocking {
        val pdf = copyFixture("invoices/venusta-test-market-receipt.pdf", File(context.cacheDir, "ocr-fixture.pdf"))
        val scanner = OnDeviceInvoiceScanner(context, OfflineInvoiceAi)

        val analysis = withTimeout(90_000) {
            scanner.scan(Uri.fromFile(pdf), listOf("Food", "Transport", "Shopping", "Other"), emptyList(), InvoiceScanMode.ENHANCED_OCR).getOrThrow()
        }

        assertEquals(1_760L, analysis.totalMinor)
        assertTrue("PDF analysis did not balance: $analysis", analysis.balancesExactly)
        assertEquals(14 * 60 + 32, analysis.transactionMinuteOfDay)
    }

    @Test
    fun nimbusAiReadsAnInvoiceImage() = runBlocking {
        val client = AiRuntimeClient(context)
        assumeTrue("Nimbus AI must be installed for the device bridge test", client.isInstalled())
        val image = copyFixture("invoices/venusta-test-market-receipt.png", File(context.cacheDir, "invoice_ai/bridge-fixture.png"))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", image)

        val transcription = withTimeout(240_000) {
            client.generate(
                systemPrompt = "Read only the supplied receipt image and return visible text only.",
                prompt = "Transcribe the visible receipt exactly, one printed line per line.",
                imageUri = uri,
                maxOutputTokens = 1024
            )
        }

        assertTrue(transcription.isNotBlank())
        assertTrue(transcription.contains("17.60"))
        assertTrue(transcription.contains("VENUSTA", ignoreCase = true) || transcription.contains("Whole Milk", ignoreCase = true))
        val parsed = InvoiceParser.parse(transcription, listOf("Food", "Transport", "Shopping", "Other"), today = LocalDate.of(2026, 8, 25))
        assertEquals(1_760L, parsed.totalMinor)
    }

    /** Nimbus AI says when a reply stopped at its limit; half a receipt must not pass as a whole one. */
    @Test
    fun aReceiptThatDoesNotFitTheReplyIsRefused() = runBlocking {
        val client = AiRuntimeClient(context)
        assumeTrue("Nimbus AI must be installed for the device bridge test", client.isInstalled())
        val image = copyFixture("invoices/venusta-test-market-receipt.png", File(context.cacheDir, "invoice_ai/bridge-fixture.png"))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", image)

        val reply = withTimeout(240_000) {
            runCatching { client.generate(INVOICE_TRANSCRIPTION_SYSTEM_PROMPT, INVOICE_TRANSCRIPTION_PROMPT, uri, maxOutputTokens = 32) }
        }

        assertTrue(reply.toString(), reply.exceptionOrNull()?.message.orEmpty().contains("longer than the model's limit"))
    }

    private fun copyFixture(assetName: String, destination: File): File {
        destination.parentFile?.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open(assetName).use { input ->
            destination.outputStream().use(input::copyTo)
        }
        return destination
    }
}

private object OfflineInvoiceAi : InvoiceAiGateway {
    override fun isInstalled() = false

    override suspend fun generate(
        systemPrompt: String,
        prompt: String,
        imageUri: Uri?,
        maxOutputTokens: Int,
        responseSchema: String?
    ): String = error("Offline OCR test must not call Runtime")
}
