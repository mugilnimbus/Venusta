package com.venusta.app.ledger

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoanMathTest {
    @Test fun `derives nominal annual rate from principal payment and term`() {
        val rate = deriveAnnualInterestBps(principalMinor = 400_000, monthlyPaymentMinor = 18_879, months = 23)

        assertTrue(rate != null && rate in 800..900)
    }

    @Test fun `payment total below principal is invalid`() {
        assertNull(deriveAnnualInterestBps(120_000, 9_000, 12))
    }
}
