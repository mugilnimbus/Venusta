package com.venusta.app.ui

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportsScreenTest {
    private val today = LocalDate.of(2026, 8, 9)
    private fun expense(id: String, amount: Long, category: String, date: LocalDate) =
        Transaction(id, amount, TransactionType.EXPENSE, category, "Bank", date.toEpochDay())

    @Test fun `a month is shown in weeks with spending and income in their own week`() {
        val state = FinanceState(transactions = listOf(
            expense("food-1", 2_000, "Food", today), expense("food-2", 1_000, "Food", today.minusDays(4)), expense("travel", 4_500, "Travel", today.minusMonths(1)),
            Transaction("income", 10_000, TransactionType.INCOME, "Salary", "Bank", today.toEpochDay())
        ))
        val query = ReportQuery(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31))
        val buckets = makeRangeBuckets(reportLines(PersonalBook(state), query), query, ReportRangeMode.MONTH)
        assertEquals(listOf("1-7", "8-14", "15-21", "22-28", "29-31"), buckets.map { it.label })
        assertEquals(listOf(1_000L, 2_000L, 0L, 0L, 0L), buckets.map { it.expense })
        assertEquals(listOf(0L, 10_000L, 0L, 0L, 0L), buckets.map { it.income })
    }
}
