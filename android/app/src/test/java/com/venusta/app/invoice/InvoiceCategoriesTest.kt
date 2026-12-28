package com.venusta.app.invoice

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceCategoriesTest {
    private val today = LocalDate.of(2026, 6, 30)
    private val categories = listOf("Food", "Shopping", "Other")
    private fun parse(text: String, currency: String? = "EUR", monthFirst: Boolean = false) =
        InvoiceParser.parse(text, categories, today = today, currencyCode = currency, monthFirst = monthFirst)
    private fun invoice(vararg items: String) = InvoiceAnalysis(
        merchant = "Shop", date = LocalDate.of(2026, 12, 1), totalMinor = 100L * items.size,
        lines = items.map { InvoiceLineCandidate(description = it, amountMinor = 100, category = "Other", confidence = .3f, categoryReason = "", source = CategorySuggestionSource.LOCAL_RULE) },
        rawText = "", totalPrinted = true, totalCrossChecked = true
    )

    @Test fun `local model can only propose a new category until user accepts it`() {
        val original = InvoiceAnalysis(
            merchant = "Shop", date = LocalDate.of(2026, 8, 24), totalMinor = 500,
            lines = listOf(InvoiceLineCandidate(description = "Mystery item", amountMinor = 500, category = "Other", confidence = .2f, categoryReason = "fallback", source = CategorySuggestionSource.LOCAL_RULE)),
            rawText = "Shop\nMystery item 5.00\nTotal 5.00"
        )
        val response = """{"record_type":"EXPENSE","assignments":[{"index":0,"category":"Other","suggested_new_category":"Pet care","confidence":0.99,"reason":"no existing category fits"}]}"""

        val updated = InvoiceCategories.applyLlmResponse(original, response, listOf("Food", "Other"))

        assertEquals("Other", updated.lines.single().category)
        assertEquals("Pet care", updated.lines.single().suggestedNewCategory)
    }

    @Test fun `a printed time wins over the model's time`() {
        val base = parse("SHOP\n12/03/2026 12:41\nMilk 2.50\nTOTAL 2.50")
        val result = InvoiceCategories.applyLlmResponse(base, """{"assignments":[],"transaction_time":"14:32"}""", categories)
        assertEquals(12 * 60 + 41, result.transactionMinuteOfDay)
    }

    @Test fun `the model cannot preselect income`() {
        val base = parse("SHOP\n12/03/2026\nMilk 2.50\nTOTAL 2.50")
        val result = InvoiceCategories.applyLlmResponse(base, """{"assignments":[],"record_type":"INCOME","record_type_confidence":0.9}""", categories)
        assertEquals(ScannedRecordType.EXPENSE, result.suggestedRecordType)
        assertTrue(result.warnings.any { "income" in it })
    }
}
