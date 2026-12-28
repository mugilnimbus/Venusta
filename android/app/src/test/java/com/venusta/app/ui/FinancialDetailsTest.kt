package com.venusta.app.ui

import com.venusta.app.reports.ReportLine
import com.venusta.app.reports.ReportLineType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class FinancialDetailsTest {
    private fun line(category: String, note: String, item: String = "") = ReportLine(
        "one", LocalDate.of(2026, 8, 25), "Personal", ReportLineType.EXPENSE, category, "Bank", 820, "EUR", note = note, lineItemDescription = item
    )

    @Test fun `a line shows its receipt item, else its note, else its category`() {
        assertEquals("Milk", reportLineDisplayName(line("Food", "Tesco • Milk", "Milk")))
        assertEquals("Tesco", reportLineDisplayName(line("Food", "Tesco • by card")))
        assertEquals("Food", reportLineDisplayName(line("Food", "")))
    }
}
