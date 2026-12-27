package com.venusta.app.edits

import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.completeScheduledOccurrence
import com.venusta.app.ledger.nextScheduledDue
import com.venusta.app.ledger.rebaseScheduledCompletions
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Repeating payments and marking one of them as paid. */
class ScheduleEdits(private val ledger: LedgerWriter) {
    fun saveScheduledPayment(
        id: String? = null,
        title: String,
        amountMinor: Long,
        category: String,
        account: String,
        startDate: LocalDate,
        intervalCount: Int,
        intervalUnit: ScheduleIntervalUnit,
        reminderDaysBefore: Int,
        note: String,
        active: Boolean = true
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank() || amountMinor <= 0 || intervalCount !in 1..10_000 || reminderDaysBefore !in setOf(1, 3)) return
        val existing = id?.let { currentId -> ledger.state.scheduledPayments.firstOrNull { it.id == currentId } }
        val item = ScheduledPayment(
            id = id ?: UUID.randomUUID().toString(), title = cleanTitle.take(160), amountMinor = amountMinor,
            category = category.trim().take(80), account = account.trim().take(80), startEpochDay = startDate.toEpochDay(),
            intervalCount = intervalCount, intervalUnit = intervalUnit, reminderDaysBefore = reminderDaysBefore,
            note = note.trim().take(2_000), active = active
        ).let { edited -> existing?.let { rebaseScheduledCompletions(it, edited) } ?: edited }
        ledger.update(listOf(saved("SCHEDULED_PAYMENT", item.id, item))) { current ->
            current.copy(scheduledPayments = listOf(item) + current.scheduledPayments.filterNot { it.id == item.id })
        }
    }

    fun deleteScheduledPayment(id: String) {
        ledger.update(listOf(deleted("SCHEDULED_PAYMENT", id))) { current ->
            current.copy(scheduledPayments = current.scheduledPayments.filterNot { it.id == id })
        }
    }

    fun markScheduledPaymentPaid(id: String, paymentDate: LocalDate = LocalDate.now()): String? {
        val schedule = ledger.state.scheduledPayments.firstOrNull { it.id == id } ?: return null
        val due = nextScheduledDue(schedule) ?: return null
        val transaction = Transaction(
            id = UUID.randomUUID().toString(), amountMinor = schedule.amountMinor, type = TransactionType.EXPENSE,
            category = schedule.category, account = schedule.account, epochDay = paymentDate.toEpochDay(),
            note = listOf(schedule.title, schedule.note).filter(String::isNotBlank).distinct().joinToString(" • "), scheduledPaymentId = schedule.id,
            scheduledDueEpochDay = due.toEpochDay(),
            minuteOfDay = if (paymentDate == LocalDate.now()) LocalTime.now().let { it.hour * 60 + it.minute } else null
        )
        val completed = completeScheduledOccurrence(schedule, due.toEpochDay())
        val written = ledger.update(listOf(
            saved("TRANSACTION", transaction.id, transaction),
            saved("SCHEDULED_PAYMENT", completed.id, completed)
        )) { current ->
            current.copy(
                transactions = listOf(transaction) + current.transactions,
                scheduledPayments = listOf(completed) + current.scheduledPayments.filterNot { it.id == completed.id }
            )
        }
        return transaction.id.takeIf { written }
    }
}
