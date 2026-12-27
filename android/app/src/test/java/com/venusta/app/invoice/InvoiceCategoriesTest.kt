package com.venusta.app.invoice

import com.venusta.app.data.expenseCategories
import com.venusta.app.data.expenseCategoryGuide
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    private fun reply(vararg rows: Triple<Int, String, String?>) = rows.joinToString(",", "{\"assignments\":[", "]}") { (index, category, new) ->
        """{"index":$index,"category":"$category","suggested_new_category":${new?.let { "\"$it\"" }},"confidence":0.9,"reason":"r"}"""
    }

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

    @Test fun `local model may choose a canonical existing custom category`() {
        val original = InvoiceAnalysis(
            merchant = "Vet", date = LocalDate.of(2026, 8, 24), totalMinor = 500,
            lines = listOf(InvoiceLineCandidate(description = "Dog medicine", amountMinor = 500, category = "Other", confidence = .2f, categoryReason = "fallback", source = CategorySuggestionSource.LOCAL_RULE)),
            rawText = ""
        )
        val response = """```json
            {"assignments":[{"index":0,"category":"pets","confidence":0.93,"reason":"veterinary item"}]}
            ```""".trimIndent()

        val updated = InvoiceCategories.applyLlmResponse(original, response, listOf("Food", "Pets", "Other"))

        assertEquals("Pets", updated.lines.single().category)
        assertEquals(CategorySuggestionSource.ON_DEVICE_LLM, updated.lines.single().source)
    }

    @Test fun `prompt makes the closed category contract explicit`() {
        val prompt = InvoiceCategories.categoryPrompt(
            "Market", listOf(InvoiceLineCandidate(description = "Milk", amountMinor = 200, category = "Food", confidence = .7f, categoryReason = "rule", source = CategorySuggestionSource.LOCAL_RULE)),
            listOf("Food", "Pets", "Other"), emptyList()
        )

        assertTrue(prompt.contains("Prefer exactly one category"))
        assertTrue(prompt.contains("suggested_new_category"))
        assertTrue(prompt.contains("CATEGORY_GUIDE=Food:") && !prompt.contains("Eating out"))
        assertTrue(prompt.contains("ALLOWED_CATEGORIES"))
        assertTrue(prompt.contains("Pets"))
    }

    @Test fun `electricity title is bills`() {
        assertEquals("Bills", InvoiceCategories.categoryForTitle("Electricity", expenseCategories))
    }

    @Test fun `groceries title is food`() {
        assertEquals("Food", InvoiceCategories.categoryForTitle("Groceries", expenseCategories))
    }

    @Test fun `unknown title leaves the category alone`() {
        assertNull(InvoiceCategories.categoryForTitle("Flat share deposit", expenseCategories))
        assertNull(InvoiceCategories.categoryForTitle("", expenseCategories))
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

    @Test fun `one answer decides every item of the same proposal`() {
        val read = InvoiceCategories.applyLlmResponse(
            invoice("Rose bush", "Soil", "Bread", "Tent"),
            reply(Triple(0, "Other", "Garden"), Triple(1, "Other", "garden"), Triple(2, "Food", "Bakery"), Triple(3, "Other", "Camping")), expenseCategories
        )
        // A proposal next to a category that fits is noise.
        assertEquals(listOf("Garden", "Garden", null, "Camping"), read.lines.map { it.suggestedNewCategory })
        val accepted = InvoiceCategories.decideCategory(read.lines, "Garden", "Garden")
        assertEquals(listOf("Garden", "Garden", "Food", "Other"), accepted.map { it.category })
        assertEquals("Camping", InvoiceCategories.pendingCategory(accepted))
        val chosen = InvoiceCategories.decideCategory(accepted, "Camping", "Travel")
        assertEquals("Travel", chosen.last().category)
        assertNull(InvoiceCategories.pendingCategory(chosen))
    }

    @Test fun `a proposal that exists is used without asking`() {
        val read = InvoiceCategories.applyLlmResponse(invoice("Shampoo"), reply(Triple(0, "Other", "personal care")), expenseCategories)
        assertEquals("Personal care", read.lines.single().category)
        assertNull(read.lines.single().suggestedNewCategory)
    }

    @Test fun `plain rules use the new categories`() {
        fun category(title: String) = InvoiceCategories.categoryForTitle(title, expenseCategories)
        assertEquals("Personal care", category("Argan oil shampoo"))
        assertEquals("Eating out", category("Lunch"))
        assertEquals("Food", category("Coffee beans"))
        assertEquals("Alcohol", category("Red wine"))
        assertEquals("Household", category("Paper towels"))
        assertEquals("Transport", category("Petrol"))
        assertEquals(expenseCategories.toSet(), expenseCategoryGuide.keys)
    }
}
