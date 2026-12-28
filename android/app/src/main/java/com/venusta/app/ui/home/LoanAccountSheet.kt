package com.venusta.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.venusta.app.ledger.LoanPlanRow
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.RecordKind
import com.venusta.app.ledger.loanPlan
import com.venusta.app.ledger.loanStanding
import com.venusta.app.ledger.loanStatement
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ledger.sumExact
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.Pill
import com.venusta.app.ui.entry.friendlyDate
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One loan as an account: what is owed, every entry with the amount left after it, and the payments still to come. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LoanAccountSheet(state: FinanceState, loan: Loan, onRecordPayment: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    val today = LocalToday.current
    val currency = referenceCurrency(state, loan.account)
    val running = loan.planType == LoanPlanType.OPEN
    val standing = remember(state, loan, today) { loanStanding(loan, state, today) }
    val entries = remember(state, loan) { loanStatement(PersonalBook(state), loan).asReversed() }
    // A long mortgage has hundreds of payments, so the plan is calculated away from the screen.
    val upcoming by produceState<List<LoanPlanRow>?>(null, state, loan) { value = withContext(Dispatchers.Default) { loanPlan(loan, state).filterNot { it.paid } } }
    var showPlan by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(loan.counterparty, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    loan.planType.label + if (loan.annualInterestBps > 0) " • ${minorInput(loan.annualInterestBps)} % a year" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text(standing.label(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(money(standing.owedMinor, currency), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRecordPayment, enabled = running || standing.owedMinor > 0, modifier = Modifier.weight(1f)) { Text(if (running) "Add money" else "Record payment") }
                    OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) { Text("Edit") }
                }
            }
            if (!running) item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Entries", !showPlan, { showPlan = false }, Modifier.weight(1f))
                    Pill("Payment plan", showPlan, { showPlan = true }, Modifier.weight(1f))
                }
            }
            if (showPlan) {
                val rows = upcoming
                when {
                    rows == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    rows.isEmpty() -> item { Text("No payment is due any more.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    else -> {
                        item { Text("${rows.size} payments left, with ${money(rows.sumExact { it.payment.interestMinor }, currency)} interest", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(rows) { row ->
                            AccountRow(
                                friendlyDate(row.date) + if (row.date.isBefore(today)) " • late" else "",
                                "Principal ${money(row.payment.principalMinor, currency)} • interest ${money(row.payment.interestMinor, currency)}",
                                money(row.payment.amountMinor, currency), "${money(row.leftMinor, currency)} left"
                            )
                        }
                    }
                }
            } else items(entries, key = { "${it.entry.record}" }) { line ->
                val label = when (line.entry.record.kind) {
                    RecordKind.LOAN -> if (running) (if (loan.direction == LoanDirection.BORROWED) "You got money" else "You paid") else "Loan started"
                    RecordKind.LOAN_FEE -> "Fee"
                    RecordKind.LOAN_INTEREST_ADDED -> "Unpaid interest added"
                    RecordKind.LOAN_RECONCILIATION -> "Balance from the lender"
                    else -> if (!running) "Payment" else if ((line.changeMinor > 0) == (loan.direction == LoanDirection.LENT)) "You paid" else "You got money"
                }
                AccountRow(label, friendlyDate(LocalDate.ofEpochDay(line.entry.epochDay)), (if (line.changeMinor > 0) "+" else "") + money(line.changeMinor, currency), "${money(abs(line.owedMinor), currency)} ${if (line.owedMinor < 0) "the other way" else "owed"}")
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun AccountRow(title: String, detail: String, amount: String, after: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(amount, fontWeight = FontWeight.SemiBold)
            Text(after, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
