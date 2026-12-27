package com.venusta.app.invoice

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceDatesTest {
    private val today = LocalDate.of(2026, 6, 30)
    private val categories = listOf("Food", "Shopping", "Other")
    private fun parse(text: String, currency: String? = "EUR", monthFirst: Boolean = false) =
        InvoiceParser.parse(text, categories, today = today, currencyCode = currency, monthFirst = monthFirst)
    private val invoiceDay = LocalDate.of(2026, 12, 23)
    private fun readInvoice(text: String, currency: String = "EUR") =
        InvoiceParser.parse(text, categories, today = invoiceDay, currencyCode = currency, monthFirst = false)
    private val screenshotDay = LocalDate.of(2026, 12, 16)
    private val screenshotCategories = listOf("Food", "Transport", "Other")
    private fun readScreenshot(text: String, monthFirst: Boolean = true) =
        InvoiceParser.parse(text, screenshotCategories, today = screenshotDay, currencyCode = "EUR", monthFirst = monthFirst)

    @Test fun `year first dates with slashes are read`() {
        assertEquals(LocalDate.of(2026, 3, 12), InvoiceDates.findDate(listOf("2026/03/12"))!!.date)
    }

    @Test fun `impossible dates are rejected rather than rolled over`() {
        assertNull(InvoiceDates.findDate(listOf("31/02/2026")))
    }

    @Test fun `ambiguous day and month gives a warning`() {
        val result = parse("SHOP\n03/04/2026\nMilk 2.50\nTOTAL 2.50")
        assertEquals(LocalDate.of(2026, 4, 3), result.date)
        assertTrue(result.warnings.any { "could be" in it })
    }

    @Test fun `month first locale reads US dates`() {
        val result = parse("SHOP\n04/23/2026\nMilk 2.50\nTOTAL 2.50", monthFirst = true)
        assertEquals(LocalDate.of(2026, 4, 23), result.date)
    }

    @Test fun `a future printed date falls back to today with a warning`() {
        val result = parse("SHOP\n12/03/2027\nMilk 2.50\nTOTAL 2.50")
        assertEquals(today, result.date)
        assertTrue(result.warnings.any { "future" in it })
    }

    @Test fun `the date comes from the other read when the chosen one has none`() {
        val result = InvoiceParser.crossCheck(readInvoice("SHOP\nMilk 2.50\nTOTAL 2.50"), readInvoice("SHOP\n12.12.2026\nTOTAL 2.50"))
        assertEquals(LocalDate.of(2026, 12, 12), result.date)
        assertTrue(result.dateDetected && result.warnings.none { "No reliable" in it })
    }

    @Test fun `a date with a stray comma is read`() =
        assertEquals(LocalDate.of(2026, 12, 13), readInvoice("KIOSK\n13.12.,2026 22:10\nMilk 1.00\nTOTAL 1.00").date)

    @Test fun `the invoice itself decides the order of day and month`() {
        val american = "BLUE OAK DINER\nAustin TX\n12/08/2026 7:45 PM\nPie \$9.00\nTOTAL \$9.00"
        assertEquals(LocalDate.of(2026, 12, 8), readInvoice(american, "USD").date)
        assertTrue(readInvoice(american, "USD").warnings.none { "could be" in it })
        val european = InvoiceParser.parse("SHOP\n12/08/2026\nMilk €1.00\nTOTAL €1.00", categories, today = invoiceDay, currencyCode = "EUR", monthFirst = true)
        assertEquals(LocalDate.of(2026, 8, 12), european.date)
        // Nothing says which: the usual order is used, with a warning.
        assertTrue(readInvoice("SHOP\n12/08/2026\nMilk 1.00\nTOTAL 1.00").warnings.any { "could be" in it })
        assertEquals(null, InvoiceDates.printedMonthFirst("SYDNEY CAFE\nTOTAL \$9.00"))
    }

    @Test fun `a date that would be in the future is read the other way`() {
        val result = InvoiceParser.parse("SHOP\n05/11/2026\nMilk 1.00\nTOTAL 1.00", categories, today = LocalDate.of(2026, 6, 1), currencyCode = "EUR", monthFirst = false)
        assertEquals(LocalDate.of(2026, 5, 11), result.date)
        assertTrue(result.warnings.none { "future" in it || "could be" in it })
    }

    @Test fun `a month name before the day is a date`() {
        assertEquals(LocalDate.of(2026, 12, 10), readScreenshot("SUNSET DINER\nDec 10, 2026 7:48 PM\nBurger 14.00\nTOTAL 14.00").date)
    }
}
