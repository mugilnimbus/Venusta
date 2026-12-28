package com.venusta.app.ledger

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentAccount
import com.venusta.app.data.InvestmentAccountType
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.InvestmentValuation
import com.venusta.app.reports.ReportLineType
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvestmentValueTest {
    private val today = LocalDate.of(2026, 8, 24)
    private val investment = Investment("inv", "Tiny Co", InvestmentKind.STARTUP, 10_000, today.toEpochDay())
    private val businessBank = InvestmentAccount("biz", investment.id, "Tiny Co current", InvestmentAccountType.BANK)

    private fun entry(
        id: String, type: InvestmentEntryType, amount: Long, basis: Long = 0, principal: Long = 0,
        personal: String? = DEFAULT_BANK_ACCOUNT_ID, business: String? = businessBank.id
    ) = InvestmentEntry(id, investment.id, type, amount, type.label, personal, business, null, basis, principal, epochDay = today.toEpochDay())
    private fun figures(state: FinanceState, day: LocalDate = today) = Figures(PersonalBook(state), day)

    @Test fun `contribution moves cash but is not spending or income`() {
        val state = FinanceState(investments = listOf(investment), investmentAccounts = listOf(businessBank), investmentEntries = listOf(entry("c", InvestmentEntryType.CONTRIBUTION, 100_000)))
        assertEquals(-100_000, figures(state).available)
        assertEquals(100_000, investmentSummary(PersonalBook(state), investment, today).costBasisMinor)
        val line = reportLines(PersonalBook(state), ReportQuery(today, today)).single()
        assertEquals(0, line.incomeImpactMinor)
        assertEquals(0, line.expenseImpactMinor)
        assertEquals(0, line.spendingImpactMinor)
    }

    @Test fun `company operations stay out of personal cash and reports`() {
        val state = FinanceState(
            investments = listOf(investment), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000),
                entry("r", InvestmentEntryType.OPERATING_INCOME, 40_000, personal = null),
                entry("e", InvestmentEntryType.OPERATING_EXPENSE, 10_000, personal = null)
            )
        )
        assertEquals(-100_000, figures(state).available)
        assertEquals(30_000, investmentSummary(PersonalBook(state), investment, today).businessProfitMinor)
        assertEquals(130_000, investmentSummary(PersonalBook(state), investment, today).currentValueMinor)
        assertEquals(1, reportLines(PersonalBook(state), ReportQuery(today, today)).size)
    }

    @Test fun `dividend moves personal cash and counts as income without double counting value`() {
        val state = FinanceState(
            investments = listOf(investment), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000),
                entry("r", InvestmentEntryType.OPERATING_INCOME, 20_000, personal = null),
                entry("d", InvestmentEntryType.DIVIDEND, 10_000)
            )
        )
        assertEquals(-90_000, figures(state).available)
        val lines = reportLines(PersonalBook(state), ReportQuery(today, today))
        assertEquals(10_000, lines.sumOf { it.incomeImpactMinor })
        assertEquals(110_000, investmentSummary(PersonalBook(state), investment, today).currentValueMinor)
    }

    @Test fun `sale uses disposed basis and loss does not inflate home spent`() {
        val passive = investment.copy(kind = InvestmentKind.PASSIVE)
        val state = FinanceState(
            investments = listOf(passive),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000, business = null),
                entry("s", InvestmentEntryType.INVESTMENT_SALE, 80_000, basis = 100_000, business = null)
            )
        )
        val sale = reportLines(PersonalBook(state), ReportQuery(today, today)).first { it.id == "investment:s" }
        assertEquals(20_000, sale.expenseImpactMinor)
        assertEquals(0, sale.spendingImpactMinor)
        assertEquals(0, investmentSummary(PersonalBook(state), passive, today).costBasisMinor)
        assertEquals(-20_000, investmentSummary(PersonalBook(state), passive, today).realizedGainMinor)
    }

    @Test fun `business loan and asset purchase do not create personal wealth`() {
        val state = FinanceState(
            investments = listOf(investment), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("loan", InvestmentEntryType.BUSINESS_LOAN_RECEIVED, 50_000, personal = null),
                entry("asset", InvestmentEntryType.ASSET_PURCHASE, 50_000, personal = null)
            )
        )
        val summary = investmentSummary(PersonalBook(state), investment, today)
        assertEquals(0, summary.businessCashMinor)
        assertEquals(50_000, summary.businessAssetsMinor)
        assertEquals(50_000, summary.businessLiabilitiesMinor)
        assertEquals(0, summary.currentValueMinor)
        assertEquals(0, figures(state).available)
    }

    @Test fun `latest manual valuation changes only unrealised gain`() {
        val passive = investment.copy(kind = InvestmentKind.PASSIVE)
        val state = FinanceState(
            investments = listOf(passive),
            investmentEntries = listOf(entry("c", InvestmentEntryType.CONTRIBUTION, 100_000, business = null)),
            investmentValuations = listOf(InvestmentValuation("v", passive.id, 140_000, today.toEpochDay(), "Founder update"))
        )
        val summary = investmentSummary(PersonalBook(state), passive, today)
        assertEquals(140_000, summary.currentValueMinor)
        assertEquals(40_000, summary.unrealizedGainMinor)
        assertEquals(-100_000, figures(state).available)
        assertTrue(figures(state, today).netWorth >= 40_000)
    }

    @Test fun `ownership is applied to profit but not again to owners own cost basis`() {
        val halfOwned = investment.copy(ownershipBps = 5_000)
        val state = FinanceState(
            investments = listOf(halfOwned), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000),
                entry("r", InvestmentEntryType.OPERATING_INCOME, 20_000, personal = null)
            )
        )
        assertEquals(110_000, investmentSummary(PersonalBook(state), halfOwned, today).currentValueMinor)
    }

    @Test fun `full sale has zero remaining value and standard return metrics`() {
        val passive = investment.copy(kind = InvestmentKind.PASSIVE)
        val state = FinanceState(
            investments = listOf(passive),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000, business = null),
                entry("s", InvestmentEntryType.INVESTMENT_SALE, 120_000, basis = 100_000, business = null)
            )
        )
        val summary = investmentSummary(PersonalBook(state), passive, today)
        assertEquals(0L, summary.currentValueMinor)
        assertEquals(20_000L, summary.totalReturnMinor)
        assertEquals(20.0, summary.roiPercent, 0.001)
        assertEquals(1.2, summary.moic, 0.001)
    }

    @Test fun `partial sale reduces earlier valuation proportionally`() {
        val start = today.minusDays(2)
        val passive = investment.copy(kind = InvestmentKind.PASSIVE, startEpochDay = start.toEpochDay())
        val contribution = entry("c", InvestmentEntryType.CONTRIBUTION, 100_000, business = null).copy(epochDay = start.toEpochDay())
        val sale = entry("s", InvestmentEntryType.INVESTMENT_SALE, 80_000, basis = 50_000, business = null).copy(epochDay = today.toEpochDay())
        val state = FinanceState(
            investments = listOf(passive), investmentEntries = listOf(contribution, sale),
            investmentValuations = listOf(InvestmentValuation("v", passive.id, 150_000, start.plusDays(1).toEpochDay()))
        )
        val summary = investmentSummary(PersonalBook(state), passive, today)
        assertEquals(75_000L, summary.currentValueMinor)
        assertEquals(55_000L, summary.totalReturnMinor)
        assertEquals(1.55, summary.moic, 0.001)
    }

    @Test fun `owner salary is shown separately from investment return`() {
        val state = FinanceState(
            investments = listOf(investment), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000),
                entry("r", InvestmentEntryType.OPERATING_INCOME, 20_000, personal = null),
                entry("salary", InvestmentEntryType.OWNER_SALARY, 10_000)
            )
        )
        val summary = investmentSummary(PersonalBook(state), investment, today)
        assertEquals(10_000L, summary.ownerSalaryMinor)
        assertEquals(0L, summary.distributionsMinor)
        assertEquals(10_000L, summary.totalReturnMinor)
    }

    /** A capital return below its cost basis is a realised loss. */
    @Test fun `capital return below basis reports the loss`() {
        val state = FinanceState(
            investments = listOf(investment), investmentAccounts = listOf(businessBank),
            investmentEntries = listOf(
                entry("c", InvestmentEntryType.CONTRIBUTION, 100_000),
                entry("r", InvestmentEntryType.CAPITAL_RETURN, 60_000, basis = 100_000)
            )
        )
        assertEquals(-40_000L, investmentSummary(PersonalBook(state), investment, today).realizedGainMinor)
        assertEquals(-40_000L, figures(state, today).netWorth)
        val line = reportLines(PersonalBook(state), ReportQuery(today, today)).single { it.type == ReportLineType.INVESTMENT && it.amountMinor == 60_000L }
        assertEquals(40_000L, line.expenseImpactMinor)
    }

    @Test fun `the totals of a portfolio add up every investment`() {
        val fund = Investment("fund", "Index fund", InvestmentKind.PASSIVE, startEpochDay = today.toEpochDay())
        val shop = fund.copy(id = "shop", name = "Shop")
        fun put(id: String, into: Investment, type: InvestmentEntryType, amount: Long, basis: Long = 0) =
            InvestmentEntry(id, into.id, type, amount, type.label, DEFAULT_BANK_ACCOUNT_ID, basisMinor = basis, epochDay = today.toEpochDay())
        val state = FinanceState(investments = listOf(fund, shop), investmentEntries = listOf(
            put("a", fund, InvestmentEntryType.CONTRIBUTION, 100_000), put("b", shop, InvestmentEntryType.CONTRIBUTION, 50_000),
            put("c", shop, InvestmentEntryType.INVESTMENT_SALE, 30_000, basis = 20_000)
        ))
        assertEquals(
            InvestmentTotals(currentValueMinor = 130_000, costBasisMinor = 130_000, paidInCapitalMinor = 150_000, totalReturnMinor = 10_000),
            investmentSummaries(PersonalBook(state), today).totals()
        )
        assertEquals(InvestmentTotals(0, 0, 0, 0), emptyList<InvestmentSummary>().totals())
    }
}
