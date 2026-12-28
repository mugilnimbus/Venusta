package com.venusta.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinanceState
import com.venusta.app.data.accountName
import com.venusta.app.ledger.CategoryTotal
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ledger.totals
import com.venusta.app.reports.ReportLine
import com.venusta.app.ui.ActivityRow
import com.venusta.app.ui.AppCard
import com.venusta.app.ui.EmptyState
import com.venusta.app.ui.SectionTitle
import com.venusta.app.ui.SpendingCategorySheet
import com.venusta.app.ui.reportChartColors
import com.venusta.app.ui.theme.ExpenseRed
import com.venusta.app.ui.theme.IncomeGreen
import com.venusta.app.ui.theme.VenustaVisuals

/** The newest entries. */
@Composable
internal fun RecentEntries(state: FinanceState, numbers: HomeNumbers, onOpenActivity: () -> Unit) {
    val accents = VenustaVisuals.accents
    SectionTitle("Recent", "See all", onOpenActivity)
    Column(Modifier.fillMaxWidth()) {
        numbers.recent.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = accents.glassEdge.copy(alpha = if (accents.dark) .6f else 1f))
            ActivityRow(item)
        }
    }
}

@Composable
internal fun InvestmentsCard(state: FinanceState, numbers: HomeNumbers, onOpenInvestments: () -> Unit) {
    SectionTitle("Investments", action = "Open", onAction = onOpenInvestments, icon = Icons.Default.PieChart, description = "Stake value, cost basis and realised or unrealised return")
    Spacer(Modifier.height(16.dp))
    AppCard(Modifier.fillMaxWidth()) {
        if (numbers.home.figures.investments.isEmpty()) {
            Text("No investments yet", fontWeight = FontWeight.SemiBold)
            Text("Track passive holdings or a startup without mixing company cash into personal Overall.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val totals = numbers.home.figures.investments.totals()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Current stake value"); Text(money(totals.currentValueMinor, state.currencyCode), fontWeight = FontWeight.Bold) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Remaining cost basis"); Text(money(totals.costBasisMinor, state.currencyCode)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Total return"); Text(money(totals.totalReturnMinor, state.currencyCode, true), color = if (totals.totalReturnMinor >= 0) IncomeGreen else ExpenseRed) }
        }
    }
}

/** Where the available money is held. */
@Composable
internal fun AccountBalancesCard(state: FinanceState, numbers: HomeNumbers) {
    AppCard(Modifier.fillMaxWidth()) {
        numbers.availableByAccount.forEach { (account, balance) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(state.accountName(account), fontWeight = FontWeight.SemiBold)
                Text(money(balance, referenceCurrency(state, account), signed = true), fontWeight = FontWeight.Bold, color = if (balance < 0) ExpenseRed else IncomeGreen)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("This is where your available ${numbers.inEachCurrency { it.figures.available }} is held. Transfers between liquid assets keep this total unchanged; paying a card or moving value to a non-liquid account reduces available cash without reducing net worth.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun OwedAccountsCard(state: FinanceState, numbers: HomeNumbers) {
    AppCard(Modifier.fillMaxWidth()) { numbers.owedByAccount.forEach { (account, balance) -> Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(state.accountName(account), fontWeight = FontWeight.SemiBold); Text(money(-balance, referenceCurrency(state, account), signed = true), fontWeight = FontWeight.Bold, color = if (balance > 0) ExpenseRed else IncomeGreen) } } }
}

/** All spending by category; tap it for the entries. */
@Composable
internal fun SpendingCard(numbers: HomeNumbers, onAdd: () -> Unit) {
    var details by remember { mutableStateOf<CurrencyNumbers?>(null) }
    AppCard(Modifier.fillMaxWidth()) {
        val spent = numbers.byCurrency.filter { it.categories.isNotEmpty() }
        if (spent.isEmpty()) EmptyState("No spending yet", "Personal, expense-set, and shared-group spending will appear here.", "Add entry", onAdd)
        else Column(verticalArrangement = Arrangement.spacedBy(20.dp)) { spent.forEach { own -> CategoryBreakdown(own.categories, own.currency) { details = own } } }
    }
    details?.let { own ->
        SpendingCategorySheet(
            title = "Overall spending by category",
            categories = own.categories,
            currency = own.currency,
            amountOf = { it.spendingImpactMinor },
            onDismiss = { details = null }
        )
    }
}

/**
 * Spending by category as one stacked bar and an aligned list: colour, name, amount, share.
 * It lines up at any width, which a donut with a loose legend did not.
 */
@Composable
private fun CategoryBreakdown(items: List<CategoryTotal<ReportLine>>, currency: String, onOpen: () -> Unit) {
    val accents = VenustaVisuals.accents
    val colors = reportChartColors()
    val total = items.sumOf { it.totalMinor }.coerceAtLeast(1L)
    // Five named rows at most; the rest share one "Other" row in a neutral colour.
    val shown = if (items.size <= 5) items else items.take(4) + items.drop(4).let { rest -> CategoryTotal("Other", rest.sumOf { it.totalMinor }, rest.flatMap { it.entries }) }
    val colorOf = { index: Int, item: CategoryTotal<ReportLine> -> if (item.category == "Other" && items.size > 5) accents.muted else colors[index % colors.size] }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(money(total, currency), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text("  spent", style = MaterialTheme.typography.bodyMedium, color = accents.muted, modifier = Modifier.padding(bottom = 3.dp))
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            shown.forEachIndexed { index, item ->
                Box(Modifier.weight(item.totalMinor.coerceAtLeast(1L).toFloat()).fillMaxHeight().background(colorOf(index, item)))
            }
        }
        Spacer(Modifier.height(14.dp))
        shown.forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(colorOf(index, item), CircleShape))
                Spacer(Modifier.width(12.dp))
                Text(item.category, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(money(item.totalMinor, currency), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${(item.totalMinor * 100 / total)}%", style = MaterialTheme.typography.bodySmall, color = accents.muted,
                    textAlign = TextAlign.End, modifier = Modifier.width(48.dp)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text("Categories and entries", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
