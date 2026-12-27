package com.venusta.app.ledger

import androidx.compose.material.icons.filled.Category
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JournalTest {
    private val bank = LedgerAccount(AccountKey.Own("bank"), AccountKind.ASSET, "EUR", liquid = true)
    private val food = LedgerAccount(AccountKey.Category("Food"), AccountKind.EXPENSE, "EUR")
    private fun entry(id: String, day: Long, amount: Long, minute: Int? = null, kind: RecordKind = RecordKind.TRANSACTION) =
        JournalEntry(RecordRef(kind, id), day, id, listOf(Posting(bank, -amount), Posting(food, amount)), minute)

    @Test fun `an entry that does not add up to zero is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            JournalEntry(RecordRef(RecordKind.TRANSACTION, "t"), 1, "t", listOf(Posting(bank, -500), Posting(food, 499)))
        }
    }

    @Test fun `each currency must add up to zero on its own`() {
        val rupees = LedgerAccount(AccountKey.Own("india"), AccountKind.ASSET, "INR", liquid = true)
        assertThrows(IllegalArgumentException::class.java) {
            JournalEntry(RecordRef(RecordKind.TRANSFER, "t"), 1, "t", listOf(Posting(bank, -500), Posting(rupees, 500)))
        }
    }

    @Test fun `a balance adds up the postings until the end of a day`() {
        val journal = Journal(listOf(entry("a", 1, 100), entry("b", 2, 20), entry("c", 3, 3)))
        assertEquals(-120L, journal.balance(bank, LocalDate.ofEpochDay(2)))
        assertEquals(-123L, journal.balance(bank))
        assertEquals(123L, journal.balance(food))
    }

    @Test fun `changes come by day and time with the opening first`() {
        val journal = Journal(listOf(entry("late", 5, 1, minute = 900), entry("no time", 5, 1), entry("early", 5, 1, minute = 60), entry("opening", 5, 1, kind = RecordKind.OPENING), entry("before", 4, 1)))
        assertEquals(listOf("before", "opening", "early", "late", "no time"), journal.changes(bank).map { it.first.record.id })
    }

    @Test fun `a balance that does not fit fails instead of turning negative`() {
        val journal = Journal(listOf(entry("a", 1, Long.MAX_VALUE), entry("b", 1, 2)))
        assertThrows(ArithmeticException::class.java) { journal.balance(food) }
    }
}
