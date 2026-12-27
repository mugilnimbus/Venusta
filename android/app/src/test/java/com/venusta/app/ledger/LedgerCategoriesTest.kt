package com.venusta.app.ledger

import com.venusta.app.data.Budget
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerCategoriesTest {
    @Test fun `an accepted category joins the ledger once`() {
        val item = Transaction(
            "t", 300, TransactionType.EXPENSE, "Mixed", DEFAULT_BANK_ACCOUNT_ID, 1, "",
            lineItems = listOf("Garden", "garden", "Food").mapIndexed { i, name -> TransactionLineItem("$i", name, 100, name) }
        )
        val added = FinanceState().newCategories(item)
        assertEquals(listOf("Garden"), added.map { it.name })
        assertTrue(FinanceState().let { it.copy(categories = it.categories + added) }.newCategories(item).isEmpty())
    }

    @Test fun `category catalogue includes custom and previously used names without duplicates`() {
        val state = FinanceState(
            budgets = listOf(Budget("Pets", 5_000), Budget("food", 10_000)),
            transactions = listOf(Transaction("t1", 100, TransactionType.EXPENSE, "Education", "Bank", 1, "Book"))
        )

        val categories = state.availableExpenseCategories()

        assertTrue("Pets" in categories)
        assertTrue("Education" in categories)
        assertEquals(1, categories.count { it.equals("Food", true) })
    }
}
