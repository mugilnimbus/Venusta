package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanDirection
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.accountCurrency
import com.venusta.app.ledger.investmentSummaries
import com.venusta.app.ledger.loanStanding
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ledger.totalsByCategory
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Draws a chart in the chat. The model says what to chart, and Venusta takes the values from the records. A model that
 * copies the values itself gives one entry as the total of its category, or adds entries up wrongly.
 */
internal class AssistantChartTool(private val state: FinanceState, private val today: LocalDate) {
    private val book = PersonalBook(state)

    /** The points of one currency. Amounts of two currencies never share a chart. */
    private data class Series(val currencyCode: String?, val points: List<ChartPoint>)

    fun showChart(args: JSONObject): AssistantToolResult {
        args.requireOnly("type", "title", "data", "by", "period", "start", "end", "x", "y", "currency")
        val typeName = args.optionalReference("type")
        val type = ChartType.entries.firstOrNull { it.name.equals(typeName, ignoreCase = true) } ?: throw ToolContractException(
            "INVALID_ENUM", "type '${typeName.orEmpty()}' is not valid.", "Use type=bar, line or pie."
        )
        val title = args.optionalReference("title")?.take(80) ?: throw ToolContractException("MISSING_ARGUMENT", "title is required.", "Send a short title.")
        val data = args.optionalReference("data")?.lowercase()
        val range = args.dateRange(today)
        val by = args.optionalReference("by")?.lowercase() ?: if (type == ChartType.LINE) "month" else "category"
        if (by !in GROUPS) throw ToolContractException("INVALID_ENUM", "by '$by' is not valid.", "Use by=category, account, month or day.")
        val series = when (data) {
            "spending" -> entries(range, by) { it.spentMinor }
            "income" -> entries(range, by) { it.earnedMinor }
            "income_and_spending" -> incomeAndSpending(range)
            "balances" -> balances()
            "loans" -> loans()
            "investments" -> investments()
            "own_numbers" -> ownNumbers(args)
            else -> throw ToolContractException("INVALID_ENUM", "data '${data.orEmpty()}' is not valid.", "Use data=${DATA.joinToString()}.")
        }.map { if (data == "own_numbers") it else it.copy(points = it.points.only(args)) }.filter { it.points.isNotEmpty() }
        if (series.isEmpty()) throw ToolContractException(
            "NOTHING_TO_CHART", "The records have no $data${range?.let { " from ${it.first} to ${it.second}" }.orEmpty()}.",
            "Tell the user that there is nothing to draw, in one sentence.", retryable = false
        )
        val overTime = data in setOf("spending", "income") && by in TIME
        val dated = data in setOf("spending", "income", "income_and_spending")
        val subtitle = if (!dated) (if (data == "own_numbers") "" else "As of $today") else range?.let { "${it.first} to ${it.second}" } ?: "All entries"
        val charts = series.map { one ->
            val fitting = when {
                // A slice cannot be negative, and one point makes no line.
                type == ChartType.PIE && one.points.any { it.valueMinor < 0 } -> ChartType.BAR
                type == ChartType.LINE && one.points.size < 2 -> ChartType.BAR
                else -> type
            }
            AssistantChart(fitting, title, subtitle, one.currencyCode, if (overTime) one.points else one.points.largest(if (fitting == ChartType.PIE) MAX_SLICES else MAX_BARS))
        }
        return AssistantToolResult(
            JSONObject().put("status", "OK").put("tool", "show_chart").put("shown", true)
                .put("charts", JSONArray(charts.map { chart ->
                    JSONArray(chart.points.take(MAX_BARS).map { "${it.label} ${chart.currencyCode?.let { code -> toolMoney(it.valueMinor, code) } ?: chart.shown(it.valueMinor)}" })
                })).toString(),
            charts = charts
        )
    }

    private fun entries(range: Pair<LocalDate, LocalDate>?, by: String, part: (LedgerEntry) -> Long): List<Series> =
        entriesIn(range).filter { part(it) != 0L }.groupBy { it.currencyCode }.toSortedMap(homeFirst).map { (currency, entries) ->
            val totals = entries.totalsByCategory({ it.groupName(by) }, part)
            Series(currency, if (by in TIME) overTime(totals.associate { it.category to it.totalMinor }, by) else totals.map { ChartPoint(it.category, it.totalMinor) })
        }

    /** Every month or day from the first to the last one with an entry, so a gap shows as zero. */
    private fun overTime(totals: Map<String, Long>, by: String): List<ChartPoint> {
        val names = if (by == "month") generateSequence(YearMonth.parse(totals.keys.min())) { it.plusMonths(1) }.map { it.toString() to it.format(MONTH) }
            else generateSequence(LocalDate.parse(totals.keys.min())) { it.plusDays(1) }.map { it.toString() to it.format(DAY) }
        val points = names.takeWhile { it.first <= totals.keys.max() }.map { ChartPoint(it.second, totals[it.first] ?: 0L) }.take(MAX_TIMES + 1).toList()
        if (points.size > MAX_TIMES) throw ToolContractException(
            "OUT_OF_RANGE", "The chart has more than $MAX_TIMES ${by}s.", if (by == "day") "Send by=month, or a shorter period." else "Send a shorter period."
        )
        return points
    }

    private fun incomeAndSpending(range: Pair<LocalDate, LocalDate>?): List<Series> =
        entriesIn(range).filter { it.isIncome || it.isSpending }.groupBy { it.currencyCode }.toSortedMap(homeFirst).map { (currency, entries) ->
            Series(currency, listOf(ChartPoint("Income", entries.sumOf { it.earnedMinor }), ChartPoint("Spending", entries.sumOf { it.spentMinor })))
        }

    private fun entriesIn(range: Pair<LocalDate, LocalDate>?) = ledgerEntries(book).filter { range == null || it.date in range.first..range.second }

    /** What a credit card owes is below zero. */
    private fun balances(): List<Series> = state.financialAccounts.filter { it.active }.groupBy { accountCurrency(state, it) }.toSortedMap(homeFirst).map { (currency, accounts) ->
        Series(currency, accounts.map { account ->
            ChartPoint(account.name, book.balance(account.id, today) * if (account.type == FinancialAccountType.CREDIT_CARD) -1 else 1)
        })
    }

    private fun loans(): List<Series> = state.loans.groupBy { referenceCurrency(state, it.account) }.toSortedMap(homeFirst).map { (currency, loans) ->
        Series(currency, loans.map { loan ->
            val standing = loanStanding(loan, state, today)
            ChartPoint(if (standing.direction == LoanDirection.BORROWED) "You owe ${loan.counterparty}" else "${loan.counterparty} owes you", standing.owedMinor)
        }.filter { it.valueMinor > 0 })
    }

    private fun investments(): List<Series> = listOf(Series(book.home, investmentSummaries(book, today).filterNot { it.investment.archived }
        .map { ChartPoint(it.investment.name, it.currentValueMinor) }))

    /** Numbers that the user typed. [AssistantTurnRunner] checks that they did. */
    private fun ownNumbers(args: JSONObject): List<Series> {
        val labels = args.list("x")
        val values = args.list("y").map { value ->
            parseMinor(value) ?: throw ToolContractException("INVALID_ARGUMENT", "y has '$value', which is not a number.", "Send y as plain numbers such as 12.50.")
        }
        if (labels.size != values.size || labels.isEmpty()) throw ToolContractException(
            "INVALID_ARGUMENT", "x has ${labels.size} labels and y has ${values.size} values.", "Send one label in x for each value in y, in the same order."
        )
        val currency = args.optionalReference("currency")?.uppercase()?.takeIf { it.matches(Regex("[A-Z]{3}")) }
        return listOf(Series(currency, labels.zip(values, ::ChartPoint)))
    }

    /** Only the records that x names, such as two of the accounts. */
    private fun List<ChartPoint>.only(args: JSONObject): List<ChartPoint> {
        if (!args.has("x")) return this
        val names = args.list("x")
        return filter { point -> names.any { it.equals(point.label, ignoreCase = true) } }.ifEmpty { this }
    }

    /** At most [count] points: the smallest ones share the last. */
    private fun List<ChartPoint>.largest(count: Int): List<ChartPoint> {
        if (size <= count) return this
        val sorted = sortedByDescending { it.valueMinor }
        return sorted.take(count - 1) + ChartPoint("All others", sorted.drop(count - 1).sumOf { it.valueMinor })
    }

    private fun JSONObject.list(key: String): List<String> {
        val array = opt(key) as? JSONArray ?: throw ToolContractException("MISSING_ARGUMENT", "$key is required as a list.", "Send $key as a list, one item for each value.")
        return (0 until array.length()).map { array.get(it).toString().trim().take(40) }.filter(String::isNotEmpty)
    }

    private val homeFirst = compareBy<String> { it != book.home }.thenBy { it }

    companion object {
        val DATA = listOf("spending", "income", "income_and_spending", "balances", "loans", "investments", "own_numbers")
        /** A chart has one colour for each slice, and there are seven. */
        const val MAX_SLICES = 7
        const val MAX_BARS = 15
        const val MAX_TIMES = 31
        private val TIME = setOf("month", "day")
        private val GROUPS = TIME + setOf("category", "account")
        private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    }
}
