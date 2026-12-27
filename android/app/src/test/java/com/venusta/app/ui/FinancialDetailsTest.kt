package com.venusta.app.ui

import com.venusta.app.reports.ReportLine
import com.venusta.app.reports.ReportLineType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class FinancialDetailsTest {
    @Test fun `groups category totals and keeps individual invoice items`() {
        val date = LocalDate.of(2026, 8, 25)
        val lines = listOf(
            ReportLine("one", date, "Personal", ReportLineType.EXPENSE, "Food", "Bank", 820, "EUR", expenseImpactMinor = 820, note = "Tesco", lineItemDescription = "Milk"),
            ReportLine("two", date, "Personal", ReportLineType.EXPENSE, "Food", "Bank", 180, "EUR", expenseImpactMinor = 180, note = "Cafe", lineItemDescription = "Coffee"),
            ReportLine("three", date, "Personal", ReportLineType.EXPENSE, "Travel", "Bank", 650, "EUR", expenseImpactMinor = 650, note = "Bus")
        )

        val groups = spendingCategoryDetails(lines) { it.expenseImpactMinor }

        assertEquals(listOf("Food", "Travel"), groups.map { it.category })
        assertEquals(1_000L, groups.first().totalMinor)
        assertEquals(listOf("Milk", "Coffee"), groups.first().entries.map(::reportLineDisplayName))
    }
}
