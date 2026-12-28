package com.venusta.app.invoice

import org.junit.Assert.assertEquals
import org.junit.Test

class InvoiceRowsTest {
    @Test fun `separate OCR description and price columns are rebuilt into receipt rows`() {
        val rebuilt = reconstructInvoiceRows(
            listOf(
                PositionedInvoiceText("Whole Milk", 20, 100, 140, 124),
                PositionedInvoiceText("EUR 2.40", 260, 101, 350, 125),
                PositionedInvoiceText("Brown Bread", 20, 140, 155, 164),
                PositionedInvoiceText("EUR 1.80", 260, 141, 350, 165),
                PositionedInvoiceText("TOTAL", 20, 220, 100, 248),
                PositionedInvoiceText("EUR 4.20", 260, 221, 350, 249)
            )
        )

        assertEquals("Whole Milk EUR 2.40\nBrown Bread EUR 1.80\nTOTAL EUR 4.20", rebuilt)
    }
}
