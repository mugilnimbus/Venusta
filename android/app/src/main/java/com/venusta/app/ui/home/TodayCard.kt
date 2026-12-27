package com.venusta.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.ledger.UpcomingPaymentKind
import com.venusta.app.ledger.money
import com.venusta.app.ui.FinancialDetailLine
import com.venusta.app.ui.FinancialMetricDetail
import com.venusta.app.ui.FinancialMetricDialog
import com.venusta.app.ui.FitText
import com.venusta.app.ui.GradientButton
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.auroraGradient
import com.venusta.app.ui.glass
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Today in one sentence, the next payment, and the numbers of this cycle behind "Breakdown". */
@Composable
internal fun TodayCard(state: FinanceState, numbers: HomeNumbers, onRecordLoanPayment: (Loan) -> Unit, onPaySchedule: (ScheduledPayment) -> Unit) {
    val now = LocalToday.current
    val accents = VenustaVisuals.accents
    var showCycleBreakdown by rememberSaveable { mutableStateOf(false) }
    var metricDetail by remember { mutableStateOf<FinancialMetricDetail?>(null) }
    fun detail(
        title: String,
        amount: Long,
        meaning: String,
        calculation: String,
        lines: List<FinancialDetailLine> = emptyList(),
        outgoing: Boolean = false
    ) {
        metricDetail = FinancialMetricDetail(title, amount, meaning, calculation, lines, outgoing)
    }
    val nextDue = numbers.upcoming.firstOrNull { !it.incoming }
    val showCash = state.homePanels.showCashRequirement
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).glass(RoundedCornerShape(24.dp)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(auroraGradient(), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text("TODAY", style = MaterialTheme.typography.labelSmall, color = accents.muted, letterSpacing = .6.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            buildAnnotatedString {
                if (nextDue != null) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(nextDue.title) }
                    append(" of ${money(nextDue.amountMinor, state.currencyCode)} is ${dueWords(nextDue.dueDate, now)}. ")
                }
                append("You've spent ")
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(money(numbers.spentToday, state.currencyCode)) }
                append(" today and ")
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(money(numbers.spentThisCycle, state.currencyCode)) }
                append(" this cycle")
                if (showCash && numbers.cashRequirement.stillDueMinor > 0) {
                    append(", with ")
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(money(numbers.cashRequirement.stillDueMinor, state.currencyCode)) }
                    append(" still due")
                }
                append(".")
            },
            style = MaterialTheme.typography.bodyLarge
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (nextDue != null) {
                GradientButton(if (nextDue.kind == UpcomingPaymentKind.LOAN) "Record payment" else "Mark paid", onClick = {
                    if (nextDue.kind == UpcomingPaymentKind.LOAN) state.loans.firstOrNull { it.id == nextDue.referenceId }?.let(onRecordLoanPayment)
                    else state.scheduledPayments.firstOrNull { it.id == nextDue.referenceId }?.let(onPaySchedule)
                })
                Spacer(Modifier.width(4.dp))
            }
            TextButton(onClick = { showCycleBreakdown = !showCycleBreakdown }) {
                Text(if (showCycleBreakdown) "Hide breakdown" else "Breakdown", color = MaterialTheme.colorScheme.onSurface)
            }
        }
        if (showCycleBreakdown) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CycleMetricBox("Spent this cycle", numbers.spentThisCycle, state.currencyCode, Modifier.weight(1f).fillMaxHeight(), outgoing = true) {
                    detail(
                        "Spent this cycle",
                        numbers.spentThisCycle,
                        "Your economic cost during the current cycle. It resets when the next personal cycle begins.",
                        "Personal expenses, expense-set expenses, your share of shared expenses, loan interest and other spending from ${numbers.cycle.start.format(DateTimeFormatter.ofPattern("d MMM"))} to today. Loan principal and transfers are excluded.",
                        listOf(FinancialDetailLine("Counted report lines", numbers.cycleLines.count { it.spendingImpactMinor > 0L }.toString())),
                        outgoing = true
                    )
                }
                if (showCash) CycleMetricBox("Still due", numbers.cashRequirement.stillDueMinor, state.currencyCode, Modifier.weight(1f).fillMaxHeight(), outgoing = true) {
                    detail(
                        "Still due",
                        numbers.cashRequirement.stillDueMinor,
                        "Confirmed outgoing commitments through the end of this cycle that are not yet recorded as paid.",
                        "Outstanding loan instalments, subscriptions and schedules, and unsettled group amounts you owe, each added once.",
                        listOf(
                            FinancialDetailLine("Loan instalments", money(-numbers.cashRequirement.loanPaymentsDueMinor, state.currencyCode, signed = true)),
                            FinancialDetailLine("Subscriptions/schedules", money(-numbers.cashRequirement.scheduledPaymentsDueMinor, state.currencyCode, signed = true)),
                            FinancialDetailLine("Group amounts owed", money(-numbers.cashRequirement.groupAmountsOwedMinor, state.currencyCode, signed = true))
                        ),
                        outgoing = true
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (showCash) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CycleMetricBox("Expected outgo", numbers.cashRequirement.expectedOutgoMinor, state.currencyCode, Modifier.weight(1f).fillMaxHeight(), outgoing = true) {
                        detail(
                            "Expected total outgo",
                            numbers.cashRequirement.expectedOutgoMinor,
                            "Everything already paid in this cycle plus confirmed obligations that are still due.",
                            "Paid so far + Still due.",
                            listOf(
                                FinancialDetailLine("Paid so far", money(-numbers.cashRequirement.paidSoFarMinor, state.currencyCode, signed = true)),
                                FinancialDetailLine("Still due", money(-numbers.cashRequirement.stillDueMinor, state.currencyCode, signed = true))
                            ),
                            outgoing = true
                        )
                    }
                    CycleMetricBox("Paid so far", numbers.cashRequirement.paidSoFarMinor, state.currencyCode, Modifier.weight(1f).fillMaxHeight(), outgoing = true) {
                        detail("Paid so far", numbers.cashRequirement.paidSoFarMinor, "Cash that has already left your asset accounts in this cycle.", "Confirmed asset-account outflows, without transfers between your own asset accounts.", outgoing = true)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showCash) CycleMetricBox("After commitments", numbers.cashRequirement.availableAfterCommitmentsMinor, state.currencyCode, Modifier.weight(1f).fillMaxHeight()) {
                    detail(
                        "Available after commitments",
                        numbers.cashRequirement.availableAfterCommitmentsMinor,
                        "The money expected to remain usable after every still-due commitment in this cycle is paid.",
                        "Overall balance minus Still due. Already-paid amounts are not subtracted again."
                    )
                }
                CycleMetricBox("Account out", numbers.accountOutThisCycle, state.currencyCode, Modifier.weight(1f).fillMaxHeight(), outgoing = true) {
                    detail(
                        "Account out this cycle",
                        numbers.accountOutThisCycle,
                        "The gross amount that left your own asset accounts during this cycle.",
                        "All asset-account debits, including spending, transfers, full shared payments, loan principal, lending and investment contributions. It can be higher than Spent because not every cash movement is a cost.",
                        outgoing = true
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            CycleMetricBox("Income, all time", numbers.totalIncome, state.currencyCode, Modifier.fillMaxWidth()) {
                detail(
                    "Income",
                    numbers.totalIncome,
                    "All earned income recorded up to today. Borrowed principal and account transfers are not income.",
                    "Every report line with an earned-income impact, across your complete history. Shared income uses your share.",
                    listOf(FinancialDetailLine("Included entries", numbers.allLines.count { it.incomeImpactMinor > 0L }.toString()))
                )
            }
        }
    }
    metricDetail?.let { FinancialMetricDialog(it, state.currencyCode) { metricDetail = null } }
}

private fun dueWords(date: LocalDate, today: LocalDate): String = when {
    date.isBefore(today) -> "overdue since ${date.format(DateTimeFormatter.ofPattern("d MMM"))}"
    date == today -> "due today"
    date == today.plusDays(1) -> "due tomorrow"
    else -> "due ${date.format(DateTimeFormatter.ofPattern("d MMM"))}"
}

@Composable
private fun CycleMetricBox(
    label: String,
    amount: Long,
    currency: String,
    modifier: Modifier = Modifier,
    outgoing: Boolean = false,
    onClick: () -> Unit
) {
    val displayed = if (outgoing && amount > 0L) -amount else amount
    Column(
        modifier.fillMaxWidth().heightIn(min = 72.dp).glass(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
        Spacer(Modifier.height(4.dp))
        FitText(money(displayed, currency, signed = true), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}
