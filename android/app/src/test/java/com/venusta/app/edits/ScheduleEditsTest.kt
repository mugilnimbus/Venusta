package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.ledger.nextScheduledDue
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleEditsTest {
    private val start = LocalDate.of(2026, 3, 5)
    private val ledger = MemoryLedger()
    private val schedules = ScheduleEdits(ledger)

    private fun save(title: String = "Rent", amount: Long = 80_000, reminder: Int = 3) =
        schedules.saveScheduledPayment("rent", title, amount, "Housing", DEFAULT_BANK_ACCOUNT_ID, start, 1, ScheduleIntervalUnit.MONTHS, reminder, "")

    @Test fun `a schedule needs a title, an amount and a known reminder`() {
        save(title = " "); save(amount = 0); save(reminder = 2)
        assertTrue(ledger.operations.isEmpty())
    }

    @Test fun `marking as paid writes the expense and moves to the next due date`() {
        save()
        val id = schedules.markScheduledPaymentPaid("rent", start.plusDays(1))
        val expense = ledger.state.transactions.single()
        assertEquals(id, expense.id)
        assertEquals(listOf<Any?>(80_000L, "Housing", "Rent", start.plusDays(1).toEpochDay(), start.toEpochDay()), listOf(expense.amountMinor, expense.category, expense.note, expense.epochDay, expense.scheduledDueEpochDay))
        assertEquals(start.plusMonths(1), nextScheduledDue(ledger.state.scheduledPayments.single()))
    }

    @Test fun `changing the amount keeps the paid dates`() {
        save(); schedules.markScheduledPaymentPaid("rent", start)
        save(amount = 90_000)
        assertEquals(listOf(start.toEpochDay()), ledger.state.scheduledPayments.single().completedDueEpochDays)
    }

    @Test fun `a refused payment has no id`() {
        save(); ledger.locked = true
        assertNull(schedules.markScheduledPaymentPaid("rent", start))
    }
}
