package com.venusta.app.ledger

import com.venusta.app.data.Budget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SpendingTest {
    private fun totals(vararg entries: Pair<String, Long>) = entries.toList().totalsByCategory({ it.first }, { it.second })

    @Test fun `each category has one total with its entries, the largest first`() {
        val totals = totals("Travel" to 650, "Food" to 820, "Food" to 180)
        assertEquals(listOf("Food" to 1_000L, "Travel" to 650L), totals.map { it.category to it.totalMinor })
        assertEquals(listOf("Food" to 820L, "Food" to 180L), totals.first().entries)
    }

    @Test fun `an entry that cost nothing is not in any category`() {
        assertEquals(listOf("Food"), totals("Food" to 100, "Salary" to 0, "Refund" to -50).map { it.category })
    }

    @Test fun `spending without a category has a name`() {
        assertEquals(listOf("Uncategorised" to 100L), totals(" " to 100).map { it.category to it.totalMinor })
    }

    @Test fun `a total that is too large fails instead of turning negative`() {
        assertThrows(ArithmeticException::class.java) { totals("Food" to Long.MAX_VALUE, "Food" to 1) }
    }

    @Test fun `a budget counts its category in any letter case and nothing else`() {
        val use = budgetUse(listOf(Budget("Travel", 5_000), Budget("Food", 20_000)), totals("food" to 1_000, "Food" to 500, "Rent" to 70_000))
        assertEquals(listOf("Food" to 1_500L, "Travel" to 0L), use.map { it.budget.category to it.spentMinor })
    }
}
