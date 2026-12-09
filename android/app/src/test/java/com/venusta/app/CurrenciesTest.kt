package com.venusta.app

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.ExchangeRate
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.domain.JournalSourceType
import com.venusta.app.domain.LedgerAccountClass
import com.venusta.app.domain.LedgerAccountSubtype
import com.venusta.app.domain.MoneyBag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class CurrenciesTest {
    private val sentOn = LocalDate.of(2026, 3, 10)
    private val eurBank = FinancialAccount("acc-ie", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 200_000, openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val inrBank = FinancialAccount("acc-in", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR", openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val transfer = AccountTransfer("tr-fx", 100_000, "acc-ie", "acc-in", sentOn.toEpochDay(), receivedMinor = 9_025_000)

    private fun twoCountries(vararg more: (FinanceState) -> FinanceState): FinanceState =
        more.fold(FinanceState(currencyCode = "EUR", financialAccounts = listOf(eurBank, inrBank), transfers = listOf(transfer))) { state, change -> change(state) }

    // ---------------------------------------------------------------- Issue #36 acceptance criterion 3

    @Test
    fun sending1000EurAndReceiving90250InrKeepsBothBalancesExactAndBalancesEachCurrency() {
        val state = twoCountries()
        val conversion = ledgerConversion(state)
        assertTrue(conversion.skipped.toString(), conversion.skipped.isEmpty())
        val tx = conversion.transactions.single { it.sourceType == JournalSourceType.TRANSFER }
        assertTrue("each currency adds up to zero", MoneyBag.of(tx.postings.map { it.amount }).isZero())
        val byAccount = tx.postings.associate { conversion.accounts.first { a -> a.id == it.accountId }.name to (it.amount.minor to it.amount.currency.code) }
        assertEquals(
            mapOf(
                "Irish bank" to (-100_000L to "EUR"),
                "Currency exchange" to (100_000L to "EUR"),
                "Currency exchange (INR)" to (-9_025_000L to "INR"),
                "Indian bank" to (9_025_000L to "INR")
            ),
            byAccount
        )
        val balances = accountBalances(state, sentOn)
        assertEquals(100_000L, balances["acc-ie"])
        assertEquals(9_025_000L, balances["acc-in"])
        assertTrue(compareWithCurrentBalances(state, conversion, sentOn).isEmpty())
        assertEquals(BigDecimal("90.25"), transferRate(state, transfer))
    }

    @Test
    fun netWorthInTheHomeCurrencyUsesTheRateOfTheReportDate() {
        val later = sentOn.plusDays(10)
        val state = twoCountries({ it.copy(exchangeRates = listOf(ExchangeRate("xr-1", later.toEpochDay(), "EUR", "INR", "92"))) })
        val conversion = ledgerConversion(state)
        fun netWorth(asOf: LocalDate) = balanceSheetInHome(state, conversion.accounts, conversion::postedBalance, asOf)
        assertEquals("on the transfer day, the transfer's own rate", HomeAmount(200_000, emptySet()), netWorth(sentOn))
        // 90,250.00 INR / 92 = 980.978... EUR -> 980.98 EUR
        assertEquals("on a later day, the later rate", HomeAmount(100_000 + 98_098, emptySet()), netWorth(later))
    }

    @Test
    fun spendingInAnotherCurrencyPostsToThatCurrencysCategoryAndConvertsAtItsOwnDate() {
        val spentOn = sentOn.plusDays(1)
        val lunch = Transaction("t-inr", 50_000, TransactionType.EXPENSE, "Food", "acc-in", spentOn.toEpochDay())
        val state = twoCountries(
            { it.copy(transactions = listOf(lunch), exchangeRates = listOf(ExchangeRate("xr-later", sentOn.plusDays(30).toEpochDay(), "EUR", "INR", "100"))) }
        )
        val conversion = ledgerConversion(state)
        val food = conversion.accounts.single { it.name == "Food (INR)" }
        assertEquals("INR", food.currency.code)
        assertEquals(LedgerAccountClass.EXPENSE, food.accountClass)
        val totals = LedgerTotals.rebuild(state)
        val spent = flowInHome(state, conversion.accounts, LedgerAccountClass.EXPENSE, sentOn, sentOn.plusDays(60), totals::dailyAmounts)
        // 500.00 INR at 90.25 (the rate on the spending day) = 5.540... EUR -> 5.54 EUR; the later rate does not apply.
        assertEquals(HomeAmount(554, emptySet()), spent)
    }

    @Test
    fun aCurrencyWithoutAnyRateIsReportedMissingNotGuessed() {
        val usd = FinancialAccount("acc-us", "US bank", FinancialAccountType.BANK, openingBalanceMinor = 5_000, currencyCode = "USD", openingEpochDay = sentOn.toEpochDay())
        val state = twoCountries({ it.copy(financialAccounts = it.financialAccounts + usd) })
        val conversion = ledgerConversion(state)
        val result = balanceSheetInHome(state, conversion.accounts, conversion::postedBalance, sentOn)
        assertEquals(setOf("USD"), result.missingRates)
        assertEquals(200_000L, result.minor)
        assertNull(ExchangeRates(state).rate("USD", "EUR", sentOn.toEpochDay()))
    }

    @Test
    fun aRateIsNeverTakenFromAfterTheReportDate() {
        val state = twoCountries()
        assertNull(ExchangeRates(state).rate("EUR", "INR", sentOn.minusDays(1).toEpochDay()))
    }

    @Test
    fun anEnteredRateWorksInBothDirectionsAndTheNewestEntryWinsOnTheSameDay() {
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

    @Test
    fun conversionRoundsHalfEvenToHundredths() {
        val day = sentOn.toEpochDay()
        val rates = ExchangeRates(FinanceState(exchangeRates = listOf(ExchangeRate("xr", day, "EUR", "USD", "0.5"))))
        assertEquals(2L, rates.convert(5L, "EUR", "USD", day))
        assertEquals(4L, rates.convert(7L, "EUR", "USD", day))
        assertEquals(-2L, rates.convert(-5L, "EUR", "USD", day))
    }

    @Test
    fun onlyAPositiveDecimalWithADotIsARate() {
        assertEquals(BigDecimal("90.25"), parseRate(" 90.25 "))
        listOf("", "0", "0.0", "-1", "1,5", "1e3", "abc", "1.").forEach { assertNull(it, parseRate(it)) }
    }

    // ---------------------------------------------------------------- transfers

    @Test
    fun aTransferBetweenCurrenciesWithoutTheAmountReceivedMovesNothingAndIsListed() {
        val state = twoCountries({ it.copy(transfers = listOf(transfer.copy(receivedMinor = null))) })
        val conversion = ledgerConversion(state)
        assertEquals(listOf("tr-fx"), conversion.skipped.map { it.recordId })
        assertEquals(200_000L, accountBalances(state, sentOn)["acc-ie"])
        assertEquals(0L, accountBalances(state, sentOn)["acc-in"] ?: 0L)
        assertTrue(compareWithCurrentBalances(state, conversion, sentOn).isEmpty())
    }

    @Test
    fun aTransferInOneCurrencyIgnoresAnyReceivedAmount() {
        val cash = FinancialAccount("acc-cash", "Cash", FinancialAccountType.CASH)
        val state = FinanceState(financialAccounts = listOf(eurBank, cash), transfers = listOf(AccountTransfer("tr", 5_000, "acc-ie", "acc-cash", sentOn.toEpochDay(), receivedMinor = 1)))
        val conversion = ledgerConversion(state)
        assertTrue(conversion.accounts.none { it.subtype == LedgerAccountSubtype.FX_CLEARING })
        assertEquals(5_000L, accountBalances(state, sentOn)["acc-cash"])
        assertTrue(compareWithCurrentBalances(state, conversion, sentOn).isEmpty())
    }

    @Test
    fun anOpeningBalanceInAnotherCurrencyComesFromThatCurrencysOpeningBalances() {
        val state = twoCountries({ it.copy(financialAccounts = listOf(eurBank, inrBank.copy(openingBalanceMinor = 1_000_000))) })
        val conversion = ledgerConversion(state)
        val opening = conversion.accounts.single { it.name == "Opening balances (INR)" }
        assertEquals("INR", opening.currency.code)
        assertEquals(-1_000_000L, conversion.postedBalance(opening.id))
        assertTrue(compareWithCurrentBalances(state, conversion, sentOn).isEmpty())
    }

    // ---------------------------------------------------------------- not supported yet: listed, never wrong

    @Test
    fun aLoanPaymentFromAnAccountInAnotherCurrencyIsListedNotPosted() {
        val loan = Loan("l-inr", "Uncle", LoanDirection.BORROWED, 1_000_000, "acc-in", sentOn.toEpochDay())
        val state = twoCountries({ it.copy(loans = listOf(loan), loanPayments = listOf(LoanPayment("lp-eur", "l-inr", 10_000, 10_000, 0, "acc-ie", sentOn.plusDays(5).toEpochDay()))) })
        val conversion = ledgerConversion(state)
        assertEquals(listOf("lp-eur"), conversion.skipped.map { it.recordId })
        assertEquals("INR", conversion.accounts.single { it.id == conversion.accountIdForLoan["l-inr"] }.currency.code)
    }

    // ---------------------------------------------------------------- totals and rows

    @Test
    fun totalsWithAccountsInSeveralCurrenciesMatchTheFullConversionAndUpdateIncrementally() {
        val before = twoCountries({ it.copy(transactions = listOf(Transaction("t-1", 50_000, TransactionType.EXPENSE, "Food", "acc-in", sentOn.plusDays(1).toEpochDay()))) })
        val after = before.copy(transfers = listOf(transfer.copy(receivedMinor = 9_100_000, epochDay = sentOn.plusDays(40).toEpochDay())))
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertTrue(!update.change.rebuilt)
        assertTrue(update.totals.sameTotals(LedgerTotals.rebuild(after)))
        val conversion = ledgerConversion(after)
        conversion.accounts.forEach { account ->
            for (day in listOf(sentOn.toEpochDay(), sentOn.plusDays(41).toEpochDay(), Long.MAX_VALUE)) {
                assertEquals(account.name, conversion.postedBalance(account.id, day), update.totals.balance(account.id, day))
            }
        }
    }

    @Test
    fun changingAnAccountsCurrencyRebuildsTheTotals() {
        val before = twoCountries()
        val after = before.copy(financialAccounts = listOf(eurBank, inrBank.copy(currencyCode = "USD")))
        assertTrue(LedgerTotals.rebuild(before).update(before, after).change.rebuilt)
    }

    @Test
    fun exchangeRatesAreLedgerRecordsForUndo() {
        val before = FinanceState()
        val after = before.copy(exchangeRates = listOf(ExchangeRate("xr-1", 1, "EUR", "INR", "90")))
        assertEquals(listOf("EXCHANGE_RATE"), LedgerRecords.diff(before, after).map { it.type })
    }
}
