package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.invoice.CategorySuggestionSource
import com.venusta.app.invoice.InvoiceLineCandidate
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryEditsTest {
    private val day = LocalDate.of(2026, 5, 10)
    private val ledger = MemoryLedger()
    private val edited = mutableListOf<String>()
    private val entries = EntryEdits(ledger) { edited += it }

    private fun save(id: String? = null, amount: Long = 1_200, category: String = "Food", lines: List<TransactionLineItem> = emptyList(), note: String = " Lunch ") =
        entries.saveTransaction(id, amount, TransactionType.EXPENSE, category, DEFAULT_BANK_ACCOUNT_ID, day, note, lineItems = lines)

    private fun row(id: String, name: String, amount: Long, category: String) = InvoiceLineCandidate(id, name, amount, category, 1f, "", CategorySuggestionSource.LOCAL_RULE)

    @Test fun `a new entry is stored and queued for sync`() {
        save()
        val entry = ledger.state.transactions.single()
        assertEquals(listOf<Any>(1_200L, "Food", "Lunch", day.toEpochDay()), listOf(entry.amountMinor, entry.category, entry.note, entry.epochDay))
        assertEquals(listOf("UPSERT TRANSACTION"), ledger.synced)
        assertEquals(entry.id, ledger.operations.single().entityId)
    }

    @Test fun `saving an existing entry replaces it and keeps its link to the schedule`() {
        save("e")
        ledger.state = ledger.state.copy(transactions = ledger.state.transactions.map { it.copy(scheduledPaymentId = "rent", scheduledDueEpochDay = 7) })
        save("e", amount = 900)
        val entry = ledger.state.transactions.single()
        assertEquals(listOf<Any?>(900L, "rent", 7L), listOf(entry.amountMinor, entry.scheduledPaymentId, entry.scheduledDueEpochDay))
        assertEquals("the assistant is told which record the user edited", listOf("e", "e"), edited)
    }

    @Test fun `an entry without an amount is not saved`() {
        save(amount = 0)
        assertTrue(ledger.state.transactions.isEmpty() && ledger.operations.isEmpty())
    }

    @Test fun `item rows must add up to the payment`() {
        fun rows(vararg amounts: Long) = amounts.mapIndexed { i, it -> TransactionLineItem("$i", "Item $i", it, if (i == 0) "Food" else "Household") }
        save(lines = rows(700, 400))
        assertTrue(ledger.state.transactions.isEmpty())
        save(lines = rows(700, 500))
        assertEquals("rows of two categories make a mixed payment", "Mixed", ledger.state.transactions.single().category)
    }

    @Test fun `a category that is new to the ledger is created with the entry`() {
        save(category = "Aquarium")
        assertTrue(ledger.state.categories.any { it.name == "Aquarium" && it.type == TransactionType.EXPENSE })
        assertEquals(listOf("UPSERT CATEGORY", "UPSERT TRANSACTION"), ledger.synced)
    }

    @Test fun `a scanned invoice becomes one payment with its rows`() {
        val rows = listOf(row("a", "Bread", 300, "Food"), row("b", "Soap", 200, "Household"))
        assertEquals(1, entries.saveScannedInvoice("Corner Market", day, DEFAULT_CASH_ACCOUNT_ID, rows, null, TransactionType.EXPENSE, "faded", 605, "Card"))
        val entry = ledger.state.transactions.single()
        assertEquals(listOf<Any?>(500L, "Mixed", "Corner Market\nScan note: faded", 605, "Card"), listOf(entry.amountMinor, entry.category, entry.note, entry.minuteOfDay, entry.paymentMethod))
        assertEquals(listOf("Bread", "Soap"), entry.lineItems.map { it.description })
    }

    @Test fun `a scanned invoice that the ledger refuses is not reported as saved`() {
        ledger.locked = true
        val rows = listOf(row("a", "Bread", 300, "Food"))
        assertEquals(0, entries.saveScannedInvoice("Shop", day, DEFAULT_CASH_ACCOUNT_ID, rows, null, TransactionType.EXPENSE, "", null, ""))
    }

    @Test fun `deleting the payment of a schedule makes that due date open again`() {
        val schedules = ScheduleEdits(ledger)
        ledger.state = FinanceState(scheduledPayments = listOf(ScheduledPayment("rent", "Rent", 50_000, "Housing", DEFAULT_BANK_ACCOUNT_ID, day.toEpochDay())))
        val payment = schedules.markScheduledPaymentPaid("rent", day)!!
        assertEquals(listOf(day.toEpochDay()), ledger.state.scheduledPayments.single().completedDueEpochDays)

        entries.deleteTransaction(payment)

        assertTrue(ledger.state.transactions.isEmpty())
        assertTrue(ledger.state.scheduledPayments.single().completedDueEpochDays.isEmpty())
        assertEquals(listOf("DELETE TRANSACTION", "UPSERT SCHEDULED_PAYMENT"), ledger.synced.takeLast(2))
    }

    @Test fun `a transfer needs two different accounts`() {
        entries.saveTransfer(null, 5_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_BANK_ACCOUNT_ID, day, "")
        assertTrue(ledger.state.transfers.isEmpty())
        entries.saveTransfer("t", 5_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_CASH_ACCOUNT_ID, day, "", receivedMinor = 4_600)
        assertEquals(4_600L, ledger.state.transfers.single().receivedMinor)
        entries.deleteTransfer("t")
        assertEquals(listOf("UPSERT TRANSFER", "DELETE TRANSFER"), ledger.synced)
        assertTrue(ledger.state.transfers.isEmpty())
    }

    @Test fun `a transfer to another currency is saved only with the amount that arrived`() {
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts + FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
        entries.saveTransfer("t", 5_000, DEFAULT_BANK_ACCOUNT_ID, "inr", day, "")
        assertTrue(ledger.state.transfers.isEmpty())
        entries.saveTransfer("t", 5_000, DEFAULT_BANK_ACCOUNT_ID, "inr", day, "", receivedMinor = 450_000)
        assertEquals(450_000L, ledger.state.transfers.single().receivedMinor)
    }
}
