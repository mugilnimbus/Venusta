package com.venusta.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.ui.FloatingNavigationContentPadding
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.SectionTitle
import java.time.LocalDate

@Composable
fun HomeScreen(
    state: FinanceState,
    modifier: Modifier = Modifier,
    onAdd: () -> Unit,
    onSaveBudget: (String?, String, Long) -> Unit,
    onDeleteBudget: (String) -> Unit,
    onAddLoan: () -> Unit,
    onEditLoan: (Loan) -> Unit,
    onDeleteLoan: (String) -> Unit,
    onRecordLoanPayment: (Loan) -> Unit,
    onAddScheduledPayment: () -> Unit,
    onEditScheduledPayment: (ScheduledPayment) -> Unit,
    onDeleteScheduledPayment: (String) -> Unit,
    onMarkScheduledPaymentPaid: (String, LocalDate) -> Unit,
    onOpenInvestments: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenActivity: () -> Unit = {}
) {
    val now = LocalToday.current
    val numbers = remember(state, now) { HomeNumbers(state, now) }
    val panels = state.homePanels
    var payingSchedule by remember { mutableStateOf<ScheduledPayment?>(null) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = FloatingNavigationContentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { HomeHeader(state, onOpenSettings) }
        item { BalanceSection(state, numbers) }
        item { TodayCard(state, numbers, onRecordLoanPayment) { payingSchedule = it } }
        if (numbers.recent.isNotEmpty()) item { RecentEntries(state, numbers, onOpenActivity) }
        if (panels.showUpcomingPayments && numbers.upcoming.size > 1) item { UpcomingPaymentsCard(state, numbers, onRecordLoanPayment, { payingSchedule = it }, onAddScheduledPayment) }
        if (panels.showInvestments) item { InvestmentsCard(state, numbers, onOpenInvestments) }
        if (panels.showAccountBalances) {
            item { SectionTitle("Available by account", icon = Icons.Default.AccountBalanceWallet, description = "Where your usable money is currently held") }
            item { AccountBalancesCard(state, numbers) }
        }
        if (panels.showCreditCards && numbers.owedByAccount.isNotEmpty()) {
            item { SectionTitle("Cards and account liabilities", icon = Icons.Default.CreditCard, description = "Amounts owed; paying one moves money out of a liquid account") }
            item { OwedAccountsCard(state, numbers) }
        }
        if (panels.showLoans) item { LoansCard(state, numbers, onAddLoan, onEditLoan, onDeleteLoan, onRecordLoanPayment) }
        if (panels.showSubscriptions) item { SchedulesCard(state, onAddScheduledPayment, onEditScheduledPayment, onDeleteScheduledPayment) }
        if (panels.showCurrentCycleBudgets) item { BudgetsCard(state, numbers, onSaveBudget, onDeleteBudget) }
        if (panels.showSpendingChart) {
            item { SectionTitle("Overall spending by category", icon = Icons.Default.PieChart, description = "Personal, expense-set, and your shared-group portions") }
            item { SpendingCard(state, numbers, onAdd) }
        }
        item { Spacer(Modifier.height(72.dp)) }
    }
    payingSchedule?.let { payment ->
        PayScheduleDialog(payment, state, onDismiss = { payingSchedule = null }) { date -> onMarkScheduledPaymentPaid(payment.id, date); payingSchedule = null }
    }
}
