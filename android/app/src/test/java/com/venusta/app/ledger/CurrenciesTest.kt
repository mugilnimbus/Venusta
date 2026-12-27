package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.ExchangeRate
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CurrenciesTest {
    private val sentOn = LocalDate.of(2026, 3, 10)
    private val eurBank = FinancialAccount("acc-ie", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 200_000, openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val inrBank = FinancialAccount("acc-in", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR", openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val transfer = AccountTransfer("tr-fx", 100_000, "acc-ie", "acc-in", sentOn.toEpochDay(), receivedMinor = 9_025_000)
    private fun twoCountries(vararg more: (FinanceState) -> FinanceState): FinanceState =
        more.fold(FinanceState(currencyCode = "EUR", financialAccounts = listOf(eurBank, inrBank), transfers = listOf(transfer))) { state, change -> change(state) }

    @Test fun `a rate is never taken from after the report date`() {
        val state = twoCountries()
        assertNull(ExchangeRates(state).rate("EUR", "INR", sentOn.minusDays(1).toEpochDay()))
    }

    @Test fun `an entered rate works in both directions and the newest entry wins on the same day`() {
        val day = sentOn.toEpochDay()
        val state = FinanceState(exchangeRates = listOf(
            ExchangeRate("xr-new", day, "INR", "EUR", "0.01"),
            ExchangeRate("xr-old", day, "INR", "EUR", "0.02")
        ))
        val rates = ExchangeRates(state)
        assertEquals(0, BigDecimal("0.01").compareTo(rates.rate("INR", "EUR", day)))
        assertEquals(0, BigDecimal("100").compareTo(rates.rate("EUR", "INR", day)))
        assertEquals(10_000L, rates.convert(100L, "EUR", "INR", day))
    }

    @Test fun `conversion rounds half even to hundredths`() {
        val day = sentOn.toEpochDay()
        val rates = ExchangeRates(FinanceState(exchangeRates = listOf(ExchangeRate("xr", day, "EUR", "USD", "0.5"))))
        assertEquals(2L, rates.convert(5L, "EUR", "USD", day))
        assertEquals(4L, rates.convert(7L, "EUR", "USD", day))
        assertEquals(-2L, rates.convert(-5L, "EUR", "USD", day))
    }

    @Test fun `only a positive decimal with a dot is a rate`() {
        assertEquals(BigDecimal("90.25"), parseRate(" 90.25 "))
        listOf("", "0", "0.0", "-1", "1,5", "1e3", "abc", "1.").forEach { assertNull(it, parseRate(it)) }
    }
}
