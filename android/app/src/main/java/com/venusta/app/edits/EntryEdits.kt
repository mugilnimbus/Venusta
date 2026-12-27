package com.venusta.app.edits

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.LedgerCategory
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.invoice.InvoiceLineCandidate
import com.venusta.app.ledger.newCategories
import com.venusta.app.ledger.reopenScheduledOccurrence
import com.venusta.app.ledger.transferReceivedMinor
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Expenses, income, scanned invoices and transfers between the user's own accounts. */
class EntryEdits(private val ledger: LedgerWriter, private val onEdited: (recordId: String) -> Unit = {}) {
    fun saveTransaction(
        id: String? = null,
        amountMinor: Long,
        type: TransactionType,
        category: String,
        account: String,
        date: LocalDate,
        note: String,
        expenseSetId: String? = null,
        attachments: List<EntryAttachment> = emptyList(),
        lineItems: List<TransactionLineItem> = emptyList(),
        minuteOfDay: Int? = null,
        paymentMethod: String = ""
    ) {
        if (amountMinor <= 0) return
        id?.let(onEdited)
        val cleanLines = lineItems.mapNotNull { line ->
            val description = line.description.trim().take(160)
            val categoryName = line.category.trim().take(80)
            if (description.isBlank() || categoryName.isBlank() || line.amountMinor <= 0) null
            else line.copy(description = description, category = categoryName)
        }
        if (lineItems.isNotEmpty() && (cleanLines.size != lineItems.size || cleanLines.sumOf { it.amountMinor } != amountMinor)) return
        val parentCategory = cleanLines.map { it.category }.distinctBy { it.lowercase() }.let { categories ->
            if (categories.isEmpty()) category else categories.singleOrNull() ?: "Mixed"
        }
        val existing = id?.let { transactionId -> ledger.state.transactions.firstOrNull { it.id == transactionId } }
        val item = Transaction(
            id = id ?: UUID.randomUUID().toString(), amountMinor = amountMinor, type = type,
            category = parentCategory, account = account, epochDay = date.toEpochDay(), note = note.trim(),
            expenseSetId = expenseSetId, attachments = attachments.take(3),
            lineItems = cleanLines,
            scheduledPaymentId = existing?.scheduledPaymentId,
            scheduledDueEpochDay = existing?.scheduledDueEpochDay,
            minuteOfDay = minuteOfDay?.takeIf { it in 0..1439 },
            paymentMethod = paymentMethod.trim().take(80)
        )
        val added = ledger.state.newCategories(item)
        ledger.update(added.map(::categoryOperation) + saved("TRANSACTION", item.id, item)) {
            it.copy(categories = it.categories + added, transactions = listOf(item) + it.transactions.filterNot { existing -> existing.id == item.id })
        }
    }

    /** Saves one real payment. Item rows allocate that payment for detail, budgets, and reports. */
    fun saveScannedInvoice(
        merchant: String,
        date: LocalDate,
        account: String,
        lines: List<InvoiceLineCandidate>,
        attachment: EntryAttachment?,
        type: TransactionType,
        scanNote: String,
        minuteOfDay: Int?,
        paymentMethod: String
    ): Int {
        if (lines.isEmpty() || lines.any { it.amountMinor <= 0 }) return 0
        val cleanLines = lines.map { line -> TransactionLineItem(
            id = line.id,
            description = line.description.trim().take(160),
            amountMinor = line.amountMinor,
            category = line.category.trim().take(80)
        ) }
        if (cleanLines.any { it.description.isBlank() || it.category.isBlank() } || cleanLines.sumOf { it.amountMinor } <= 0) return 0
        val categories = cleanLines.map { it.category }.distinctBy { it.lowercase() }
        val item = Transaction(
            id = UUID.randomUUID().toString(),
            amountMinor = cleanLines.sumOf { it.amountMinor },
            type = type,
            category = categories.singleOrNull() ?: "Mixed",
            account = account,
            epochDay = date.toEpochDay(),
            note = buildString {
                append(merchant.trim().take(100).ifBlank { "Scanned invoice" })
                scanNote.trim().take(1_500).takeIf(String::isNotBlank)?.let { append("\nScan note: ").append(it) }
            },
            attachments = listOfNotNull(attachment).take(1),
            lineItems = cleanLines,
            minuteOfDay = minuteOfDay?.takeIf { it in 0..1439 },
            paymentMethod = paymentMethod.trim().take(80)
        )
        val operation = saved("TRANSACTION", item.id, item)
        val added = ledger.state.newCategories(item)
        val written = ledger.update(added.map(::categoryOperation) + operation) { current ->
            current.copy(categories = current.categories + added, transactions = listOf(item) + current.transactions)
        }
        return if (written) 1 else 0
    }

    private fun categoryOperation(category: LedgerCategory) =
        saved("CATEGORY", category.id, category)

    fun deleteTransaction(id: String) {
        onEdited(id)
        val transaction = ledger.state.transactions.firstOrNull { it.id == id }
        val schedule = transaction?.scheduledPaymentId?.let { scheduleId -> ledger.state.scheduledPayments.firstOrNull { it.id == scheduleId } }
        val reopenedSchedule = if (schedule != null && transaction.scheduledDueEpochDay != null) {
            reopenScheduledOccurrence(schedule, transaction.scheduledDueEpochDay)
        } else null
        val operations = buildList {
            add(deleted("TRANSACTION", id))
            reopenedSchedule?.let { add(saved("SCHEDULED_PAYMENT", it.id, it)) }
        }
        ledger.update(operations) { current ->
            current.copy(
                transactions = current.transactions.filterNot { it.id == id },
                scheduledPayments = reopenedSchedule?.let { reopened ->
                    listOf(reopened) + current.scheduledPayments.filterNot { it.id == reopened.id }
                } ?: current.scheduledPayments
            )
        }
    }

    fun saveTransfer(id: String? = null, amountMinor: Long, fromAccount: String, toAccount: String, date: LocalDate, note: String, receivedMinor: Long? = null) {
        if (amountMinor <= 0 || fromAccount == toAccount || (receivedMinor != null && receivedMinor <= 0)) return
        val item = AccountTransfer(id ?: UUID.randomUUID().toString(), amountMinor, fromAccount, toAccount, date.toEpochDay(), note.trim(), receivedMinor = receivedMinor)
        if (transferReceivedMinor(ledger.state, item) == null) return
        id?.let(onEdited)
        ledger.update(listOf(saved("TRANSFER", item.id, item))) { current ->
            current.copy(transfers = listOf(item) + current.transfers.filterNot { it.id == item.id })
        }
    }

    fun deleteTransfer(id: String) {
        ledger.update(listOf(deleted("TRANSFER", id))) { current ->
            current.copy(transfers = current.transfers.filterNot { it.id == id })
        }
    }
}
