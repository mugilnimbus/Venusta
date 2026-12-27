package com.venusta.app.ledger

import com.venusta.app.assistant.toolMoney
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyTest {
    @Test fun `amounts are read and written exactly`() {
        assertEquals(1_234L, parseMinor(" 12.34 "))
        assertEquals(1_250L, parseMinor("12,5"))
        assertEquals("12.34", minorInput(1_234))
        assertEquals("10000000.00", minorInput(1_000_000_000))
        // More than two decimals is refused, never rounded.
        listOf("12.345", "", "abc", "99999999999999999999").forEach { assertNull(it, parseMinor(it)) }
    }

    @Test fun `only real currencies are accepted`() {
        assertEquals("JPY", ledgerCurrencyCodeOrNull(" jpy "))
        listOf("ABC", "EURO", "XXX", "").forEach { assertNull(it, ledgerCurrencyCodeOrNull(it)) }
    }

    @Test fun `every currency is stored in hundredths`() {
        assertEquals("JPY 1000.00", toolMoney(100_000, "JPY"))
    }

    @Test fun `edit fields show exact amounts never scientific notation`() {
        assertEquals("10000000.00", minorInput(1_000_000_000L))
        assertEquals("1234.50", minorInput(123_450L))
        assertEquals("9.00", minorInput(900))
    }

    /** Extra decimals are rejected, not rounded. */
    @Test fun `entered amounts reject more than two decimals`() {
        assertNull(parseMinor("10.005"))
        assertEquals(1_050L, parseMinor("10.5"))
        assertEquals(1_000_000_000L, parseMinor(minorInput(1_000_000_000L)))
    }

    @Test fun `yen shows decimals only when the amount has them`() {
        val whole = money(100_000L, "JPY")
        assertTrue(whole, whole.contains("1,000") && !whole.contains(".00"))
        assertTrue(money(100_050L, "JPY").contains(".50"))
        assertTrue(money(100_000L, "INR").contains(".00"))
    }
}
