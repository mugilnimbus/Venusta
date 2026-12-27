package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.PersonalBook
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class EntrySearchTest {
    @Test fun `a look-up counts personal and shared records on the same day`() {
        val date = LocalDate.of(2026, 8, 25)
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("personal", 2_100, TransactionType.EXPENSE, "Other", "Bank", date.toEpochDay())),
            groups = listOf(
                FriendGroup(
                    id = "group", name = "Home", members = listOf("You", "Sam"),
                    expenses = listOf(SharedExpense("shared", "Groceries", 4_000, "Sam", listOf("You", "Sam"), date.toEpochDay()))
                )
            )
        )

        val spending = ledgerEntries(PersonalBook(state)).filter { it.date == date && it.spentMinor > 0 }
        assertEquals(setOf("transaction:personal", "group:group:shared"), spending.map { it.ref }.toSet())
        assertEquals(4_100, spending.sumOf { it.spentMinor })
    }
}
