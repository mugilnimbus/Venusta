package com.venusta.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.venusta.app.data.FinanceState
import com.venusta.app.data.accountName
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ui.FinancialDetailLine
import com.venusta.app.ui.FinancialMetricDetail
import com.venusta.app.ui.FinancialMetricDialog
import com.venusta.app.ui.FitText
import com.venusta.app.ui.GlassIconButton
import com.venusta.app.ui.LocalToday
import com.venusta.app.ui.VenustaLogo
import com.venusta.app.ui.theme.ExpenseRed
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.format.DateTimeFormatter

/** Greeting, the date, and the way to Settings. */
@Composable
internal fun HomeHeader(state: FinanceState, onOpenSettings: () -> Unit) {
    val now = LocalToday.current
    val accents = VenustaVisuals.accents
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        VenustaLogo(28.dp, contentDescription = "Venusta")
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                state.ownerName.takeIf { it.isNotBlank() && it != "You" }?.let { "Hello, $it" } ?: "Hello",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold
            )
            Text(now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), style = MaterialTheme.typography.bodyMedium, color = accents.muted)
        }
        GlassIconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Open settings", Modifier.size(20.dp)) }
    }
}

/** What can be used right now, in each currency. Tap a number to see how it is calculated. */
@Composable
internal fun BalanceSection(state: FinanceState, numbers: HomeNumbers) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        numbers.byCurrency.forEach { CurrencyBalance(state, numbers, it) }
        if (numbers.incomplete.isNotEmpty()) Text(
            "Not complete: ${numbers.incomplete.take(3).joinToString()}${if (numbers.incomplete.size > 3) " and ${numbers.incomplete.size - 3} more" else ""}. The accounts hold different currencies. Edit the entry in Activity and add the amount in the other currency.",
            style = MaterialTheme.typography.bodySmall, color = ExpenseRed
        )
    }
}

/** The balance of one currency. The home currency leads in large type. */
@Composable
private fun CurrencyBalance(state: FinanceState, numbers: HomeNumbers, own: CurrencyNumbers) {
    val leads = own === numbers.home
    val accents = VenustaVisuals.accents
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
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (leads) "Available to use" else "Available in ${own.currency}", style = MaterialTheme.typography.bodyMedium, color = accents.muted)
            if (own.figures.available < 0) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "Below zero",
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = ExpenseRed,
                    modifier = Modifier.background(ExpenseRed.copy(alpha = .14f), RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        FitText(
            money(own.figures.available, own.currency, signed = true),
            style = (if (leads) MaterialTheme.typography.displayMedium else MaterialTheme.typography.headlineMedium).copy(fontWeight = FontWeight.Light, letterSpacing = (-1).sp),
            modifier = Modifier.clickable(onClickLabel = "How this is calculated") {
                detail(
                    "Overall balance",
                    own.figures.available,
                    "Money currently available to use across your liquid asset accounts.",
                    "The current balance of every active liquid asset account is added together. Receivables, debts, cards and non-liquid assets are not included.",
                    numbers.availableByAccount.filterKeys { referenceCurrency(state, it) == own.currency }.map { (account, balance) -> FinancialDetailLine(state.accountName(account), money(balance, own.currency, signed = true)) }
                )
            }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            QuietFigure("Personal", money(own.figures.netWorth, own.currency, signed = true)) {
                detail(
                    "Personal",
                    own.figures.netWorth,
                    "Your net worth: everything you own minus everything you owe. Borrowing or lending does not change it.",
                    "All asset accounts, shared-group balances, money you lent and investment value, minus cards and other liability accounts, borrowed principal and accrued interest.",
                    listOf(
                        FinancialDetailLine("Loan receivables", money(own.figures.loansOwedToUser, own.currency, signed = true)),
                        FinancialDetailLine("Loan liabilities", money(-own.figures.loanDebt, own.currency, signed = true))
                    )
                )
            }
            QuietFigure("Owed to you", money(own.figures.owedToUser, own.currency)) {
                detail(
                    "Owed to you",
                    own.figures.owedToUser,
                    "Money other people still need to repay you. It is a receivable, not money already available in Overall.",
                    "Positive unsettled shared-group balances and outstanding loans you made are added together. Amounts you owe are kept separate and never cancel this number.",
                    listOf(
                        FinancialDetailLine("Shared groups", money(own.figures.groupsOweUser, own.currency)),
                        FinancialDetailLine("Loans you made", money(own.figures.loansOwedToUser, own.currency))
                    )
                )
            }
        }
    }
    metricDetail?.let { FinancialMetricDialog(it, own.currency) { metricDetail = null } }
}

/** A secondary number under the balance: quiet label, tappable for its calculation. */
@Composable
private fun QuietFigure(label: String, value: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}
