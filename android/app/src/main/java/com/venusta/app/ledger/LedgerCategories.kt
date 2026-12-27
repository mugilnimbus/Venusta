package com.venusta.app.ledger

import com.venusta.app.data.FinanceState
import com.venusta.app.data.LedgerCategory
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.ledgerCategoryId
import com.venusta.app.invoice.CategoryHistoryExample

fun FinanceState.availableExpenseCategories(): List<String> {
    val candidates = buildList {
        addAll(expenseCategories)
        addAll(categories.filter { it.active && it.type == TransactionType.EXPENSE }.map { it.name })
        addAll(budgets.map { it.category })
        addAll(transactions.filter { it.type == TransactionType.EXPENSE }.map { it.category })
        addAll(transactions.filter { it.type == TransactionType.EXPENSE }.flatMap { it.lineItems }.map { it.category })
        addAll(groups.flatMap { group -> group.expenses.filter { it.type == TransactionType.EXPENSE }.map { it.category } })
        addAll(scheduledPayments.map { it.category })
    }
    val seen = mutableSetOf<String>()
    return candidates.map(String::trim).filter { it.isNotBlank() && seen.add(it.lowercase()) }
}

/** Categories [item] uses that the ledger does not list yet, so every form, search and budget can offer them. */
fun FinanceState.newCategories(item: Transaction): List<LedgerCategory> =
    (if (item.lineItems.isEmpty()) listOf(item.category) else item.lineItems.map { it.category })
        .map(String::trim).filter { it.isNotBlank() && !it.equals("Mixed", true) }.distinctBy { it.lowercase() }
        .filter { name -> categories.none { it.type == item.type && it.name.equals(name, true) } }
        .map { LedgerCategory(ledgerCategoryId(item.type, it), it, item.type) }

fun FinanceState.categoryHistoryExamples(limit: Int = 24): List<CategoryHistoryExample> =
    (transactions.asSequence()
        .filter { it.type == TransactionType.EXPENSE && it.note.isNotBlank() }
        .sortedByDescending { it.epochDay }
        .flatMap { transaction ->
            if (transaction.lineItems.isEmpty()) sequenceOf(CategoryHistoryExample(transaction.note.take(180), transaction.category))
            else transaction.lineItems.asSequence().map { CategoryHistoryExample("${transaction.note.take(80)} ${it.description}", it.category) }
        })
        .distinctBy { "${it.description.lowercase()}|${it.category.lowercase()}" }
        .take(limit)
        .toList()
