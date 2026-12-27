package com.venusta.app.ledger

import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class BusinessBookTest {
    private val march = LocalDate.of(2026, 3, 1)
    private fun entry(type: InvestmentEntryType, amount: Long, day: LocalDate = march, basis: Long = 0, principal: Long = 0, account: String? = "bank", to: String? = null, category: String = type.label) =
        InvestmentEntry("$type-$day", "cafe", type, amount, category, null, account, to, basis, principal, epochDay = day.toEpochDay())
    private fun book(vararg entries: InvestmentEntry) = BusinessBook(entries.toList(), "EUR")

    @Test fun `profit is revenue and asset gain less costs, salary and interest`() {
        val period = book(
            entry(InvestmentEntryType.OPERATING_INCOME, 10_000), entry(InvestmentEntryType.OPERATING_EXPENSE, 2_000, category = "Rent"), entry(InvestmentEntryType.OWNER_SALARY, 1_000),
            entry(InvestmentEntryType.BUSINESS_LOAN_PAYMENT, 600, principal = 500), entry(InvestmentEntryType.ASSET_SALE, 700, basis = 400)
        ).period(march, march)
        assertEquals(listOf(10_000L, 3_100L, 300L, 7_200L), listOf(period.revenueMinor, period.costsMinor, period.assetGainMinor, period.profitMinor))
        assertEquals(mapOf("Rent" to 2_000L), period.costsByCategory)
    }

    @Test fun `the three kinds of cash flow add up to the money that moved`() {
        val book = book(
            entry(InvestmentEntryType.CONTRIBUTION, 50_000), entry(InvestmentEntryType.OPERATING_INCOME, 10_000), entry(InvestmentEntryType.ASSET_PURCHASE, 20_000),
            entry(InvestmentEntryType.BUSINESS_LOAN_RECEIVED, 5_000), entry(InvestmentEntryType.DIVIDEND, 1_000)
        )
        val period = book.period(march, march)
        assertEquals(listOf(10_000L, -20_000L, 54_000L), listOf(period.operatingCashMinor, period.investingCashMinor, period.financingCashMinor))
        assertEquals(44_000L, period.cashInMinor - period.cashOutMinor)
        assertEquals(mapOf("bank" to 44_000L), book.moneyByAccount(march))
    }

    @Test fun `money moved between business accounts is no cash flow`() {
        val book = book(entry(InvestmentEntryType.CONTRIBUTION, 1_000), entry(InvestmentEntryType.BUSINESS_TRANSFER, 400, march.plusDays(1), to = "till"))
        assertEquals(mapOf("bank" to 600L, "till" to 400L), book.moneyByAccount(march.plusDays(1)))
        val period = book.period(march.plusDays(1), march.plusDays(1))
        assertEquals(0L to 0L, period.cashInMinor to period.cashOutMinor)
    }

    @Test fun `assets and debt follow purchases and repayments by day`() {
        val book = book(entry(InvestmentEntryType.BUSINESS_LOAN_RECEIVED, 5_000), entry(InvestmentEntryType.ASSET_PURCHASE, 4_000), entry(InvestmentEntryType.BUSINESS_LOAN_PAYMENT, 1_100, march.plusDays(1), principal = 1_000))
        assertEquals(4_000L to 5_000L, book.assets(march) to book.debt(march))
        assertEquals(4_000L, book.debt(march.plusDays(1)))
        assertEquals(-100L, book.profit(march.plusDays(1)))
    }

    @Test fun `selling a share of the investment does not change the business`() {
        assertEquals(emptyList<JournalEntry>(), book(entry(InvestmentEntryType.INVESTMENT_SALE, 900, basis = 500)).journal.entries)
    }
}
