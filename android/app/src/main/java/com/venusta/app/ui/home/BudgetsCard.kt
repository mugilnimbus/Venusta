package com.venusta.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.data.Budget
import com.venusta.app.data.FinanceState
import com.venusta.app.ledger.money
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.BudgetDialog
import com.venusta.app.ui.EmptyState
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.theme.ExpenseRed
import java.time.format.DateTimeFormatter

/** The monthly limits and how much of each is spent. */
@Composable
internal fun BudgetsCard(state: FinanceState, numbers: HomeNumbers, onSaveBudget: (String?, String, Long) -> Unit, onDeleteBudget: (String) -> Unit) {
    var editingBudget by remember { mutableStateOf<Budget?>(null) }
    var addingBudget by remember { mutableStateOf(false) }
    var deletingBudget by remember { mutableStateOf<Budget?>(null) }
    SectionTitle("Current-cycle budgets", "Add", { addingBudget = true }, Icons.Default.Payments, "Category limits for ${numbers.cycle.start.format(DateTimeFormatter.ofPattern("d MMM"))}–${numbers.cycle.endInclusive.format(DateTimeFormatter.ofPattern("d MMM"))}")
    Spacer(Modifier.height(16.dp))
    AppCard(Modifier.fillMaxWidth()) {
        if (state.budgets.isEmpty()) {
            EmptyState("No budgets yet", "Add a custom spending category and monthly limit.", "Add budget") { addingBudget = true }
        } else {
            state.budgets.sortedBy { it.category }.forEachIndexed { index, budget ->
                val spent = numbers.home.cycleLines.filter { it.category.equals(budget.category, true) }.sumOf { it.spendingImpactMinor }
                val progress = (spent.toFloat() / budget.monthlyLimitMinor.coerceAtLeast(1)).coerceIn(0f, 1f)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(budget.category, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${money(spent, state.currencyCode)} / ${money(budget.monthlyLimitMinor, state.currencyCode)}", style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { editingBudget = budget }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Edit, "Edit ${budget.category} budget", modifier = Modifier.size(17.dp)) }
                        IconButton(onClick = { deletingBudget = budget }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.DeleteOutline, "Delete ${budget.category} budget", modifier = Modifier.size(17.dp)) }
                    }
                }
                Spacer(Modifier.height(7.dp))
                LinearProgressIndicator(
                    progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = if (progress >= .9f) ExpenseRed else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                if (index != state.budgets.lastIndex) Spacer(Modifier.height(15.dp))
            }
        }
    }
    editingBudget?.let { budget ->
        BudgetDialog(budget.category, budget.monthlyLimitMinor, { editingBudget = null }) { category, amount -> onSaveBudget(budget.category, category, amount) }
    }
    if (addingBudget) {
        BudgetDialog(null, null, { addingBudget = false }) { category, amount -> onSaveBudget(null, category, amount) }
    }
    deletingBudget?.let { budget ->
        AlertDialog(
            onDismissRequest = { deletingBudget = null },
            title = { Text("Delete ${budget.category} budget?") },
            text = { Text("Transactions in this category are kept. Only the monthly limit is removed.") },
            confirmButton = { TextButton(onClick = { onDeleteBudget(budget.category); deletingBudget = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletingBudget = null }) { Text("Cancel") } }
        )
    }
}
