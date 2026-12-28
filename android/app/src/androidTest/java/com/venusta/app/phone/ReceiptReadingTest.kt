package com.venusta.app.phone

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.invoice.InvoiceAiGateway
import com.venusta.app.invoice.OnDeviceInvoiceScanner
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReceiptReadingTest {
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
