package com.venusta.app.invoice

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceScannerTest {
    private val today = LocalDate.of(2026, 12, 23)
    private val categories = listOf("Food", "Shopping", "Other")
    private fun parse(text: String, currency: String = "EUR") =
        InvoiceParser.parse(text, categories, today = today, currencyCode = currency, monthFirst = false)

    @Test fun `a long invoice is matched in parts and a failed part keeps the others`() = runBlocking {
        val text = "SHOP\n12.12.2026\n" + (1..45).joinToString("\n") { "Item nr$it x 1.00" } + "\nTOTAL 45.00"
        val sizes = mutableListOf<Int>()
        val result = analyseInvoiceText(text, null, categories, emptyList(), "EUR", "", { _, _, schema ->
            val count = JSONObject(schema).getJSONObject("properties").getJSONObject("assignments").getInt("minItems")
            sizes += count
            if (sizes.size == 2) error("busy")
            JSONObject().put("assignments", JSONArray((0 until count).map { JSONObject().put("index", it).put("category", "Food").put("confidence", .9) })).toString()
        })
        assertEquals(listOf(20, 20, 5), sizes)
        assertEquals(25, result.lines.count { it.source == CategorySuggestionSource.ON_DEVICE_LLM })
        assertEquals(CategorySuggestionSource.ON_DEVICE_LLM, result.lines.last().source)
    }

    @Test fun `matching stops when the model is gone`() = runBlocking {
        var calls = 0
        val text = "SHOP\n12.12.2026\n" + (1..200).joinToString("\n") { "Item nr$it x 1.00" } + "\nTOTAL 200.00"
        val result = analyseInvoiceText(text, null, categories, emptyList(), "EUR", "", { _, _, _ -> calls++; error("gone") })
        assertEquals(2, calls)
        assertEquals(200, result.lines.size)
        assertTrue(result.balancesExactly)
    }

    @Test fun `a total that only the model could read waits for the user`() {
        val model = parse("SHOP\n12.12.2026\nMilk 1.00\nBread 2.00\nTOTAL 3.00")
        val unreadable = parse("Thak y")
        assertTrue(InvoiceParser.crossCheck(model, unreadable).totalUnconfirmed)
        // Text recognition that adds up is proof when the model lost its way in a long receipt.
        assertFalse(InvoiceParser.crossCheck(unreadable, model).totalUnconfirmed)
        assertFalse(InvoiceParser.crossCheck(model, model).totalUnconfirmed)
        // The sum of the items that could be read is not the total of the invoice.
        val partly = parse("2 street\nChettar 36.63\nPaste 12.00")
        assertTrue(partly.balancesExactly && partly.totalUnconfirmed)
        assertTrue(InvoiceParser.crossCheck(partly, partly).totalUnconfirmed)
        assertTrue(InvoiceParser.crossCheck(model, parse("SHOP\nMilk 1.00\nBread 3.00\nTOTAL 4.00")).totalUnconfirmed)
    }
}
