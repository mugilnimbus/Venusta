package com.venusta.app.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceImageTest {
    private fun line(degrees: Float, length: Float = 100f) = ReadLine(PositionedInvoiceText("x", 0, 0, 1, 1), degrees, length)

    @Test fun `a long PDF keeps its last page`() {
        assertEquals(listOf(0, 1, 2), invoicePages(3))
        assertEquals((0..99).toList(), invoicePages(100))
        assertEquals((0..98).toList() + 149, invoicePages(150))
    }

    @Test fun `the text direction is found for tilted, sideways and upside down photos`() {
        assertEquals(0f, textDirection(emptyList()), .01f)
        assertEquals(15f, textDirection(listOf(line(14f), line(16f), line(-80f, 40f))), .1f)
        assertEquals(90f, textDirection(listOf(line(89f), line(91f))), .1f)
        assertEquals(180f, kotlin.math.abs(textDirection(listOf(line(179f), line(-179f)))), .1f)
    }

    @Test fun `tiles cover a tall receipt and overlap`() {
        assertEquals(listOf(0), tileTops(900, 1260, 210))
        val tops = tileTops(7_987, 1_260, 210)
        assertEquals(7_987 - 1_260, tops.last())
        tops.zipWithNext().forEach { (a, b) -> assertTrue(b > a && a + 1_260 - b >= 210) }
    }
}
