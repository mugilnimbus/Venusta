package com.venusta.app.ui.entry

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryEditorPartsTest {
    @Test fun `the amount keeps digits and one point with two decimals`() {
        assertEquals("12.50", cleanAmountInput("12,50"))
        assertEquals("12.5", cleanAmountInput("12.5."))
        assertEquals("12.57", cleanAmountInput("12.5.7"))
        assertEquals("3.99", cleanAmountInput("€3.999"))
        assertEquals("", cleanAmountInput("abc"))
    }

    @Test fun `a time works with or without the colon`() {
        assertEquals(13 * 60 + 30, parseMinuteOfDay("13:30"))
        assertEquals(13 * 60 + 30, parseMinuteOfDay("1330"))
        assertEquals(9 * 60 + 5, parseMinuteOfDay("905"))
        assertEquals(null, parseMinuteOfDay("2561"))
        assertEquals(null, parseMinuteOfDay("abc"))
    }

}
