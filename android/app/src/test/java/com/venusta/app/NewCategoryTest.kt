package com.venusta.app

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.expenseCategoryGuide
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewCategoryTest {
    private fun invoice(vararg items: String) = InvoiceAnalysis(
        merchant = "Shop", date = LocalDate.of(2026, 12, 1), totalMinor = 100L * items.size,
        lines = items.map { InvoiceLineCandidate(description = it, amountMinor = 100, category = "Other", confidence = .3f, categoryReason = "", source = CategorySuggestionSource.LOCAL_RULE) },
        rawText = "", totalPrinted = true, totalCrossChecked = true
    )

    private fun reply(vararg rows: Triple<Int, String, String?>) = rows.joinToString(",", "{\"assignments\":[", "]}") { (index, category, new) ->
        """{"index":$index,"category":"$category","suggested_new_category":${new?.let { "\"$it\"" }},"confidence":0.9,"reason":"r"}"""
    }

    @Test
    fun oneAnswerDecidesEveryItemOfTheSameProposal() {
        val read = InvoiceIntelligence.applyLlmResponse(
            invoice("Rose bush", "Soil", "Bread", "Tent"),
            reply(Triple(0, "Other", "Garden"), Triple(1, "Other", "garden"), Triple(2, "Food", "Bakery"), Triple(3, "Other", "Camping")), expenseCategories
        )
        // A proposal next to a category that fits is noise.
        assertEquals(listOf("Garden", "Garden", null, "Camping"), read.lines.map { it.suggestedNewCategory })
        val accepted = InvoiceIntelligence.decideCategory(read.lines, "Garden", "Garden")
        assertEquals(listOf("Garden", "Garden", "Food", "Other"), accepted.map { it.category })
        assertEquals("Camping", InvoiceIntelligence.pendingCategory(accepted))
        val chosen = InvoiceIntelligence.decideCategory(accepted, "Camping", "Travel")
        assertEquals("Travel", chosen.last().category)
        assertNull(InvoiceIntelligence.pendingCategory(chosen))
    }

    @Test
    fun aProposalThatExistsIsUsedWithoutAsking() {
        val read = InvoiceIntelligence.applyLlmResponse(invoice("Shampoo"), reply(Triple(0, "Other", "personal care")), expenseCategories)
        assertEquals("Personal care", read.lines.single().category)
        assertNull(read.lines.single().suggestedNewCategory)
    }

    @Test
    fun aPhotoCardIsNotSavedBeforeTheCategoryIsChosen() {
        val read = InvoiceIntelligence.applyLlmResponse(invoice("Rose bush"), reply(Triple(0, "Other", "Garden")), expenseCategories)
        val card = invoiceDraft(read, null, FinanceState())
        assertEquals("Garden", card.pendingCategory)
        assertFalse(card.canSaveDirectly)
        val decided = card.withCategory("Garden", "Household")
        assertTrue(decided.warnings.toString(), decided.canSaveDirectly)
        assertEquals("Household", decided.category)
        assertEquals("Household", decided.analysis!!.lines.single().category)
    }

    @Test
    fun anAcceptedCategoryJoinsTheLedgerOnce() {
        val item = Transaction(
            "t", 300, TransactionType.EXPENSE, "Mixed", DEFAULT_BANK_ACCOUNT_ID, 1, "",
            lineItems = listOf("Garden", "garden", "Food").mapIndexed { i, name -> TransactionLineItem("$i", name, 100, name) }
        )
        val added = FinanceState().newCategories(item)
        assertEquals(listOf("Garden"), added.map { it.name })
        assertTrue(FinanceState().let { it.copy(categories = it.categories + added) }.newCategories(item).isEmpty())
    }

    @Test
    fun plainRulesUseTheNewCategories() {
        fun category(title: String) = InvoiceIntelligence.categoryForTitle(title, expenseCategories)
        assertEquals("Personal care", category("Argan oil shampoo"))
        assertEquals("Eating out", category("Lunch"))
        assertEquals("Food", category("Coffee beans"))
        assertEquals("Alcohol", category("Red wine"))
        assertEquals("Household", category("Paper towels"))
        assertEquals("Transport", category("Petrol"))
        assertEquals(expenseCategories.toSet(), expenseCategoryGuide.keys)
    }
}
