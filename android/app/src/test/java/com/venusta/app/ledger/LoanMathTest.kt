package com.venusta.app.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoanMathTest {
    @Test fun `derives nominal annual rate from principal payment and term`() {
        val rate = deriveAnnualInterestBps(principalMinor = 400_000, monthlyPaymentMinor = 18_879, months = 23)

        assertTrue(rate != null && rate in 800..900)
    }

    @Test fun `zero interest payment derives zero rate`() {
        assertEquals(0, deriveAnnualInterestBps(120_000, 10_000, 12))
    }

    @Test fun `payment total below principal is invalid`() {
        assertNull(deriveAnnualInterestBps(120_000, 9_000, 12))
    }

    @Test fun `zero interest emi divides principal across term`() {
        assertEquals(1_000L, calculateEmiPaymentMinor(12_000, 0, 12))
    }
}
