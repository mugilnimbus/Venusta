package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The eval ledger is in euros, and its today is 15 December 2026. */
class AssistantChartToolTest {
    private fun charts(arguments: String, state: FinanceState = EvalLedger.state) = AssistantChartTool(state, EvalLedger.today).showChart(JSONObject(arguments)).charts
    private fun values(chart: AssistantChart) = chart.points.map { it.label to it.valueMinor }
    private fun refusal(arguments: String): ToolContractException =
        runCatching { charts(arguments) }.exceptionOrNull() as? ToolContractException ?: error("accepted")

    /** Entries of 1.00, 2.00 and so on, each in its own category. */
    private fun spent(count: Int, account: String = DEFAULT_BANK_ACCOUNT_ID, date: (Int) -> LocalDate = { EvalLedger.today }) =
        (1..count).map { Transaction("s$account$it", it * 100L, TransactionType.EXPENSE, "C$it", account, date(it).toEpochDay()) }

    @Test fun `spending by category gives each category its total, the largest first`() {
        val chart = charts("""{"type":"pie","title":"Spending","data":"spending","by":"category","period":"THIS_MONTH"}""").single()
        assertEquals(listOf("Housing" to 90_000L, "Shopping" to 12_000L, "Food" to 11_740L, "Bills" to 1_599L), values(chart))
        assertEquals(listOf<Any?>(ChartType.PIE, "EUR", "2026-12-01 to 2026-12-15"), listOf(chart.type, chart.currencyCode, chart.subtitle))
    }

    @Test fun `a chart over time is in date order, and a month without an entry is zero`() {
        val state = EvalLedger.state.copy(transactions = EvalLedger.state.transactions + spent(1, date = { LocalDate.of(2026, 9, 4) }))
        val chart = charts("""{"type":"line","title":"Spending","data":"spending","by":"month","period":"THIS_YEAR"}""", state).single()
        assertEquals(listOf("Sep 2026" to 100L, "Oct 2026" to 0L, "Nov 2026" to 117_000L, "Dec 2026" to 115_339L), values(chart))
    }

    @Test fun `income and spending are two bars`() {
        val chart = charts("""{"type":"bar","title":"In and out","data":"income_and_spending","period":"THIS_MONTH"}""").single()
        assertEquals(listOf("Income" to 250_000L, "Spending" to 115_339L), values(chart))
    }

    @Test fun `each currency has its own chart, the home currency first`() {
        val rupees = FinancialAccount("inr", "India", FinancialAccountType.BANK, currencyCode = "INR")
        val state = EvalLedger.state.copy(financialAccounts = EvalLedger.state.financialAccounts + rupees, transactions = EvalLedger.state.transactions + spent(1, "inr"))
        val charts = charts("""{"type":"bar","title":"Spending","data":"spending","period":"THIS_MONTH"}""", state)
        assertEquals(listOf("EUR", "INR"), charts.map { it.currencyCode })
        assertEquals(listOf("C1" to 100L), values(charts[1]))
    }

    @Test fun `balances can be limited to the named accounts, and a card counts as owed`() {
        assertEquals(listOf("Bank" to 437_401L, "Savings" to 500_000L), values(charts("""{"type":"bar","title":"t","data":"balances","x":["bank","Savings"]}""").single()))
        val all = charts("""{"type":"pie","title":"t","data":"balances"}""").single()
        assertEquals("Visa" to -20_540L, values(all).first { it.first == "Visa" })
        assertEquals("a pie cannot show a debt", ChartType.BAR, all.type)
    }

    @Test fun `loans say who owes whom`() {
        assertEquals(listOf("You owe A" to 40_000L, "Sam owes you" to 5_000L), values(charts("""{"type":"bar","title":"t","data":"loans"}""").single()))
    }

    @Test fun `a pie has at most seven parts, and the rest share one without losing money`() {
        val state = EvalLedger.state.copy(transactions = spent(10))
        val chart = charts("""{"type":"pie","title":"t","data":"spending"}""", state).single()
        assertEquals(7, chart.points.size)
        assertEquals("All others" to 1_000L, values(chart).last())
        assertEquals(5_500L, chart.points.sumOf { it.valueMinor })
    }

    @Test fun `a month of days fits, and more days need months`() {
        val month = EvalLedger.state.copy(transactions = spent(2, date = { if (it == 1) LocalDate.of(2026, 11, 15) else LocalDate.of(2026, 12, 15) }))
        assertEquals(31, charts("""{"type":"line","title":"t","data":"spending","by":"day"}""", month).single().points.size)
        assertEquals("OUT_OF_RANGE", refusal("""{"type":"line","title":"t","data":"spending","by":"day","period":"THIS_YEAR"}""").code)
    }

    @Test fun `nothing to chart is an answer, not a retry`() {
        val refused = refusal("""{"type":"bar","title":"t","data":"spending","start":"2020-01-01","end":"2020-01-31"}""")
        assertEquals("NOTHING_TO_CHART", refused.code)
        assertEquals(false, refused.retryable)
    }

    @Test fun `the users own numbers keep their labels, and unequal lists are refused`() {
        assertEquals(listOf("Rent" to 90_000L, "Fun" to 15_050L), values(charts("""{"type":"bar","title":"Plan","data":"own_numbers","x":["Rent","Fun"],"y":[900,150.5]}""").single()))
        assertEquals("INVALID_ARGUMENT", refusal("""{"type":"bar","title":"Plan","data":"own_numbers","x":["Rent"],"y":[900,150]}""").code)
    }

    @Test fun `a stored chart is the same after a restart, and an unreadable one is left out`() {
        val chart = charts("""{"type":"pie","title":"Spending","data":"spending"}""").single()
        assertEquals(chart, AssistantChart.decode(chart.encode()))
        assertNull(AssistantChart.decode("{"))
        assertNull(AssistantChart.decode(null))
    }

    @Test fun `values show their currency, and plain numbers show none`() {
        val chart = AssistantChart(ChartType.BAR, "t", currencyCode = "EUR", points = emptyList())
        assertTrue(chart.shown(1_200), "€" in chart.shown(1_200))
        assertEquals("12", chart.copy(currencyCode = null).shown(1_200))
        assertEquals("12.50", chart.copy(currencyCode = null).shown(1_250))
    }
}
