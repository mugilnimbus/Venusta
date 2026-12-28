package com.venusta.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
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
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.ledger.LoanStanding
import com.venusta.app.ledger.loanStanding
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.theme.ExpenseRed
import com.venusta.app.ui.theme.IncomeGreen

/** What the user owes and is owed, and every loan. */
@Composable
internal fun LoansCard(state: FinanceState, numbers: HomeNumbers, onAddLoan: () -> Unit, onEditLoan: (Loan) -> Unit, onDeleteLoan: (String) -> Unit, onRecordLoanPayment: (Loan) -> Unit) {
    val now = LocalToday.current
    var opened by remember { mutableStateOf<Loan?>(null) }
    var deletingLoan by remember { mutableStateOf<Loan?>(null) }
    SectionTitle("Loans", "Add", { onAddLoan() }, Icons.Default.AccountBalance, "Each loan and each friend is an account; tap one to open it")
    Spacer(Modifier.height(16.dp))
    AppCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column { Text("You owe", color = MaterialTheme.colorScheme.onSurfaceVariant); Text(numbers.inEachCurrency(signed = true) { -it.figures.loanDebt }, color = ExpenseRed, fontWeight = FontWeight.Bold) }
            Column(horizontalAlignment = Alignment.End) { Text("Owed to you", color = MaterialTheme.colorScheme.onSurfaceVariant); Text(numbers.inEachCurrency { it.figures.loansOwedToUser }, color = IncomeGreen, fontWeight = FontWeight.Bold) }
        }
        Text("Personal ${numbers.inEachCurrency(signed = true) { it.figures.netWorth }} is your net worth. A loan adds the same amount to cash and to what is owed, so it changes Personal only through interest and how the money is spent.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.loans.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onAddLoan, modifier = Modifier.fillMaxWidth()) { Text("Add a loan or a friend") }
        } else {
            Spacer(Modifier.height(10.dp)); HorizontalDivider(); Spacer(Modifier.height(4.dp))
            state.loans.sortedByDescending { it.startEpochDay }.forEach { loan ->
                val standing = loanStanding(loan, state, now)
                val currency = referenceCurrency(state, loan.account)
                Row(Modifier.fillMaxWidth().clickable { opened = loan }.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(loan.counterparty, fontWeight = FontWeight.SemiBold)
                        Text("${standing.label()} ${money(standing.owedMinor, currency)}", style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(loan.purpose.label.takeIf { loan.purpose != LoanPurpose.CASH }, loan.planType.label).joinToString(" • "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(enabled = standing.owedMinor > 0 || loan.planType == LoanPlanType.OPEN, onClick = { onRecordLoanPayment(loan) }) { Icon(Icons.Default.Payments, "Record payment") }
                    IconButton(onClick = { onEditLoan(loan) }) { Icon(Icons.Default.Edit, "Edit loan") }
                    IconButton(onClick = { deletingLoan = loan }) { Icon(Icons.Default.DeleteOutline, "Delete loan") }
                }
            }
        }
    }
    opened?.let { loan ->
        LoanAccountSheet(state, loan, onRecordPayment = { opened = null; onRecordLoanPayment(loan) }, onEdit = { opened = null; onEditLoan(loan) }, onDismiss = { opened = null })
    }
    deletingLoan?.let { loan ->
        val paymentCount = state.loanPayments.count { it.loanId == loan.id }
        AlertDialog(
            onDismissRequest = { deletingLoan = null },
            title = { Text("Delete loan with ${loan.counterparty}?") },
            text = { Text("The loan and $paymentCount recorded payment(s) will be permanently removed.") },
            confirmButton = { TextButton(onClick = { onDeleteLoan(loan.id); deletingLoan = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletingLoan = null }) { Text("Cancel") } }
        )
    }
}

internal fun LoanStanding.label() = when {
    owedMinor == 0L -> "Settled"
    direction == LoanDirection.BORROWED -> "You owe"
    else -> "Owed to you"
}
