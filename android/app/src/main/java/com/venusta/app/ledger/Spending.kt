package com.venusta.app.ledger

import com.venusta.app.data.Budget

/** What the [entries] of one category add up to. */
data class CategoryTotal<out T>(val category: String, val totalMinor: Long, val entries: List<T>)

/** One total for each category, the largest first. An entry that cost nothing is in none. The entries must be in one currency (M-12). */
fun <T> Iterable<T>.totalsByCategory(category: (T) -> String, amount: (T) -> Long): List<CategoryTotal<T>> =
    filter { amount(it) > 0L }.groupBy { category(it).ifBlank { "Uncategorised" } }
        .map { (name, entries) -> CategoryTotal(name, entries.sumExact(amount), entries) }.sortedByDescending { it.totalMinor }

/** A budget and what is spent of it in the cycle. */
data class BudgetUse(val budget: Budget, val spentMinor: Long)

/** The budgets by name. [spending] is this cycle's, in the home currency. A budget counts its category in any letter case. */
fun budgetUse(budgets: List<Budget>, spending: List<CategoryTotal<*>>): List<BudgetUse> = budgets.sortedBy { it.category }.map { budget ->
    BudgetUse(budget, spending.filter { it.category.equals(budget.category, ignoreCase = true) }.sumExact { it.totalMinor })
}
