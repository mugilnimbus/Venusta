package com.venusta.app.edits

import com.venusta.app.data.Budget
import com.venusta.app.data.ExpenseSet
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Monthly category limits and named expense sets. */
class BudgetEdits(private val ledger: LedgerWriter) {
    fun saveBudget(originalCategory: String?, category: String, amountMinor: Long) {
        val clean = category.trim()
        if (clean.isBlank() || clean.length > 80 || amountMinor <= 0) return
        val original = originalCategory?.trim()
        val operations = buildList {
            if (original != null && !original.equals(clean, true)) {
                add(deleted("BUDGET", FinanceRepository.stableId("budget:$original")))
            }
            val budget = Budget(clean, amountMinor)
            add(saved("BUDGET", FinanceRepository.stableId("budget:$clean"), budget))
        }
        ledger.update(operations) { state ->
            state.copy(budgets = state.budgets.filterNot {
                it.category.equals(clean, true) || (original != null && it.category.equals(original, true))
            } + Budget(clean, amountMinor))
        }
    }

    fun deleteBudget(category: String) {
        ledger.update(listOf(deleted("BUDGET", FinanceRepository.stableId("budget:$category")))) { state ->
            state.copy(budgets = state.budgets.filterNot { it.category == category })
        }
    }

    fun saveExpenseSet(id: String? = null, name: String, description: String) {
        val clean = name.trim()
        if (clean.isBlank() || clean.length > 120) return
        val item = ExpenseSet(id ?: UUID.randomUUID().toString(), clean, description.trim().take(500))
        ledger.update(listOf(saved("EXPENSE_SET", item.id, item))) { state ->
            state.copy(expenseSets = listOf(item) + state.expenseSets.filterNot { it.id == item.id })
        }
    }

    fun deleteExpenseSet(id: String, deleteEntries: Boolean = true) {
        val members = ledger.state.transactions.filter { it.expenseSetId == id }
        val operations = buildList {
            members.forEach { transaction ->
                if (deleteEntries) add(deleted("TRANSACTION", transaction.id))
                else {
                    val detached = transaction.copy(expenseSetId = null)
                    add(saved("TRANSACTION", detached.id, detached))
                }
            }
            // Parent last keeps remote readers consistent even when a very large cascade spans
            // more than one bounded sync batch.
            add(deleted("EXPENSE_SET", id))
        }
        ledger.update(operations) { current ->
            deleteExpenseSetFromState(current, id, deleteEntries)
        }
    }
}

internal fun deleteExpenseSetFromState(state: FinanceState, id: String, deleteEntries: Boolean): FinanceState = state.copy(
    expenseSets = state.expenseSets.filterNot { it.id == id },
    transactions = if (deleteEntries) state.transactions.filterNot { it.expenseSetId == id }
    else state.transactions.map { if (it.expenseSetId == id) it.copy(expenseSetId = null) else it }
)
