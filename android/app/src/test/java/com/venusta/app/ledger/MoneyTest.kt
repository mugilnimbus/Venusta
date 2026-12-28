package com.venusta.app.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    /** Extra decimals are rejected, not rounded. */
    @Test fun `entered amounts reject more than two decimals`() {
        assertNull(parseMinor("10.005"))
        assertEquals(1_050L, parseMinor("10.5"))
        assertEquals(1_000_000_000L, parseMinor(minorInput(1_000_000_000L)))
    }
}
