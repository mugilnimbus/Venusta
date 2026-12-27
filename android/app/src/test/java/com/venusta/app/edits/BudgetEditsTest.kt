package com.venusta.app.edits

import com.venusta.app.data.Budget
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.ExpenseSet
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetEditsTest {
    private val member = Transaction("inside", 1_000, TransactionType.EXPENSE, "Travel", DEFAULT_BANK_ACCOUNT_ID, 1, expenseSetId = "trip")
    private val unrelated = Transaction("outside", 500, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, 1)
    private val ledger = MemoryLedger(FinanceState(budgets = listOf(Budget("Food", 40_000)), expenseSets = listOf(ExpenseSet("trip", "Solo trip")), transactions = listOf(member, unrelated)))
    private val budgets = BudgetEdits(ledger)

    @Test fun `a category has one limit, whatever the letter case`() {
        budgets.saveBudget(null, "food", 25_000)
        assertEquals(listOf(Budget("food", 25_000)), ledger.state.budgets)
    }

    @Test fun `renaming a budget removes the old one, on the server too`() {
        budgets.saveBudget("Food", "Groceries", 30_000)
        assertEquals(listOf(Budget("Groceries", 30_000)), ledger.state.budgets)
        assertEquals(listOf("DELETE BUDGET", "UPSERT BUDGET"), ledger.synced)
    }

    @Test fun `a budget needs a category and an amount`() {
        budgets.saveBudget(null, " ", 100)
        budgets.saveBudget(null, "Travel", 0)
        assertTrue(ledger.operations.isEmpty())
    }

    @Test fun `deleting an expense set deletes its entries, the set last`() {
        budgets.deleteExpenseSet("trip", deleteEntries = true)
        assertEquals(listOf("outside"), ledger.state.transactions.map { it.id })
        assertTrue(ledger.state.expenseSets.isEmpty())
        assertEquals(listOf("DELETE TRANSACTION", "DELETE EXPENSE_SET"), ledger.synced)
    }

    @Test fun `deleting an expense set can keep its entries outside the set`() {
        budgets.deleteExpenseSet("trip", deleteEntries = false)
        assertEquals(listOf(member.copy(expenseSetId = null), unrelated), ledger.state.transactions)
        assertEquals(listOf("UPSERT TRANSACTION", "DELETE EXPENSE_SET"), ledger.synced)
    }
}
