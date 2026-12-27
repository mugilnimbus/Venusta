package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.invoice.InvoiceParser
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPhotoDraftTest {
    private fun invoice(vararg items: String) = InvoiceAnalysis(
        merchant = "Shop", date = LocalDate.of(2026, 12, 1), totalMinor = 100L * items.size,
        lines = items.map { InvoiceLineCandidate(description = it, amountMinor = 100, category = "Other", confidence = .3f, categoryReason = "", source = CategorySuggestionSource.LOCAL_RULE) },
        rawText = "", totalPrinted = true, totalCrossChecked = true
    )
    private fun reply(vararg rows: Triple<Int, String, String?>) = rows.joinToString(",", "{\"assignments\":[", "]}") { (index, category, new) ->
        """{"index":$index,"category":"$category","suggested_new_category":${new?.let { "\"$it\"" }},"confidence":0.9,"reason":"r"}"""
    }
    private val today = LocalDate.of(2026, 12, 16)
    private val categories = listOf("Food", "Transport", "Other")
    private fun parse(text: String, monthFirst: Boolean = true) =
        InvoiceParser.parse(text, categories, today = today, currencyCode = "EUR", monthFirst = monthFirst)
    private val accounts = listOf(
        FinancialAccount("bank", "Bank", FinancialAccountType.BANK),
        FinancialAccount("cash", "Cash", FinancialAccountType.CASH),
        FinancialAccount("visa", "Visa", FinancialAccountType.CREDIT_CARD)
    )

    @Test fun `a photo card is not saved before the category is chosen`() {
        val read = InvoiceCategories.applyLlmResponse(invoice("Rose bush"), reply(Triple(0, "Other", "Garden")), expenseCategories)
        val card = invoiceDraft(read, null, FinanceState())
        assertEquals("Garden", card.pendingCategory)
        assertFalse(card.canSaveDirectly)
        val decided = card.withCategory("Garden", "Household")
        assertTrue(decided.warnings.toString(), decided.canSaveDirectly)
        assertEquals("Household", decided.category)
        assertEquals("Household", decided.analysis!!.lines.single().category)
    }

    @Test fun `the photo card account follows the payment line`() {
        assertEquals("cash", photoAccount("CASH 10.00", accounts)?.id)
        assertEquals("cash", photoAccount("BAR 5,00", accounts)?.id)
        assertEquals("visa", photoAccount("VISA ***** 4821 11.47", accounts)?.id)
        assertEquals("visa", photoAccount("Credit card", accounts)?.id)
        assertEquals("bank", photoAccount("Card transaction", accounts)?.id)
        assertEquals("bank", photoAccount("", accounts)?.id)
        // No account named for the brand: the first account, not a guess.
        assertEquals("bank", photoAccount("MASTERCARD", accounts)?.id)
    }

    @Test fun `an income screenshot becomes an income card`() {
        val analysis = parse("Payment received\n+€750.00\nfrom Studio North\n9 Dec 2026")
        val draft = invoiceDraft(analysis, null, FinanceState(financialAccounts = accounts))
        assertEquals(TransactionType.INCOME, draft.type)
    }
}
