package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CurrenciesTest {
    private val state = FinanceState(currencyCode = "EUR", financialAccounts = listOf(
        FinancialAccount("ie", "Irish bank", FinancialAccountType.BANK), FinancialAccount("in", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR")
    ))

    @Test fun `the two amounts of an entry give its rate`() {
        assertEquals("90.25", exchangeRate(100_000, 9_025_000)!!.toPlainString())
        assertEquals("0.01108", exchangeRate(9_025_000, 100_000)!!.toPlainString())
        assertNull(exchangeRate(0, 100))
    }

    @Test fun `a typed rate gives the other amount, rounded half even to hundredths`() {
        assertEquals(9_025_000L, atRate(100_000, BigDecimal("90.25")))
        assertEquals(2L, atRate(5, BigDecimal("0.5")))
        assertEquals(4L, atRate(7, BigDecimal("0.5")))
        assertNull("an amount below one hundredth", atRate(1, BigDecimal("0.001")))
        assertNull("an amount too large to store", atRate(Long.MAX_VALUE, BigDecimal("2")))
    }

    @Test fun `only a positive decimal with a dot is a rate`() {
        assertEquals(BigDecimal("90.25"), parseRate(" 90.25 "))
        listOf("", "0", "0.0", "-1", "1,5", "1e3", "abc", "1.").forEach { assertNull(it, parseRate(it)) }
    }

    @Test fun `an account in the currency of the entry pays the same amount, another one the entered amount`() {
        assertEquals(1_000L, accountAmount(state, "ie", "EUR", 1_000, null))
        assertEquals("an amount entered by mistake does not count", 1_000L, accountAmount(state, "ie", "EUR", 1_000, 5))
        assertEquals(90_250L, accountAmount(state, "in", "EUR", 1_000, 90_250))
        assertNull(accountAmount(state, "in", "EUR", 1_000, null))
        assertNull(transferReceivedMinor(state, AccountTransfer("t", 1_000, "ie", "in", 1)))
    }

    @Test fun `a figure shows each currency apart and leaves out empty ones`() {
        assertEquals("${money(5_500, "EUR")} and ${money(50_000, "INR")}", moneyInEach(listOf("EUR" to 5_500L, "INR" to 50_000L, "USD" to 0L)))
        assertEquals("the home currency always shows", money(0, "EUR"), moneyInEach(listOf("EUR" to 0L, "INR" to 0L)))
    }
}
