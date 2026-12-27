package com.venusta.app.ledger

import com.venusta.app.data.Debt
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupBookTest {
    private val day = LocalDate.of(2026, 4, 1)
    private fun expense(amount: Long, paidBy: String, vararg shared: String) = SharedExpense("e", "Dinner", amount, paidBy, shared.toList(), day.toEpochDay())
    private fun book(vararg entries: SharedExpense, settlements: List<Settlement> = emptyList()) =
        GroupBook(FriendGroup("g", "Trip", listOf("You", "Maya", "Alex"), expenses = entries.toList(), settlements = settlements), "EUR")

    @Test fun `an equal split gives the payer what the others owe`() {
        val book = book(expense(9_000, "You", "You", "Maya", "Alex"))
        assertEquals(mapOf("You" to 6_000L, "Maya" to -3_000L, "Alex" to -3_000L), book.balances(day))
        assertEquals(setOf(Debt("Maya", "You", 3_000), Debt("Alex", "You", 3_000)), book.debts(day).toSet())
    }

    @Test fun `a settlement reduces the debt from its own day`() {
        val book = book(expense(5_000, "You", "You", "Maya"), settlements = listOf(Settlement("s", "Maya", "You", 1_000, day.plusDays(1).toEpochDay())))
        assertEquals(2_500L, book.debts(day).single().amountMinor)
        assertEquals(1_500L, book.debts(day.plusDays(1)).single().amountMinor)
    }

    @Test fun `cents that do not divide go to the first names in the alphabet`() {
        assertEquals(mapOf("You" to 67L, "Maya" to -33L, "Alex" to -34L), book(expense(100, "You", "You", "Maya", "Alex")).balances(day))
    }

    @Test fun `income that one member received is owed to the others`() {
        val book = book(expense(2_000, "You", "You", "Maya").copy(type = TransactionType.INCOME))
        assertEquals(mapOf("You" to -1_000L, "Maya" to 1_000L, "Alex" to 0L), book.balances(day))
    }

    @Test fun `debts in a circle are settled with the fewest payments`() {
        val book = book(expense(3_000, "You", "Maya"), expense(3_000, "Maya", "Alex"))
        assertEquals(listOf(Debt("Alex", "You", 3_000)), book.debts(day))
    }

    @Test fun `a renamed member keeps one balance`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Maya"), memberAccounts = listOf(GroupMemberAccount("u1", "you", "You"), GroupMemberAccount("u2", "maya", "Maya")),
            expenses = listOf(expense(1_000, "Old name", "You", "Old name").copy(paidByUserId = "u2", participantUserIds = listOf("u1", "u2"))))
        assertEquals(mapOf("You" to -500L, "Maya" to 500L), GroupBook(group, "EUR").balances(day))
    }
}
