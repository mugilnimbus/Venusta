package com.venusta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.ledger.CategoryTotal
import com.venusta.app.ledger.money
import com.venusta.app.reports.ReportLine
import com.venusta.app.ui.theme.ExpenseRed
import java.time.format.DateTimeFormatter

internal data class FinancialDetailLine(
    val label: String,
    val value: String
)

internal data class FinancialMetricDetail(
    val title: String,
    val amountMinor: Long,
    val meaning: String,
    val calculation: String,
    val lines: List<FinancialDetailLine> = emptyList(),
    val outgoing: Boolean = false
)

@Composable
internal fun FinancialMetricDialog(
    detail: FinancialMetricDetail,
    currency: String,
    onDismiss: () -> Unit
) {
    val displayedAmount = if (detail.outgoing && detail.amountMinor > 0L) -detail.amountMinor else detail.amountMinor
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(detail.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    money(displayedAmount, currency, signed = true),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (displayedAmount < 0L) ExpenseRed else MaterialTheme.colorScheme.onSurface
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("What it means", fontWeight = FontWeight.SemiBold)
                    Text(detail.meaning, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("How it is calculated", fontWeight = FontWeight.SemiBold)
                    Text(detail.calculation, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (detail.lines.isNotEmpty()) {
                    HorizontalDivider()
                    detail.lines.forEach { line ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(line.label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(line.value, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

internal fun reportLineDisplayName(line: ReportLine): String = line.lineItemDescription
    .ifBlank { line.note.substringBefore(" • ").trim() }
    .ifBlank { line.category }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpendingCategorySheet(
    title: String,
    categories: List<CategoryTotal<ReportLine>>,
    currency: String,
    amountOf: (ReportLine) -> Long,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Tap a category to see every transaction included in its total.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 620.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(categories, key = { it.category }) { group ->
                    var expanded by remember(group.category) { mutableStateOf(false) }
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.large
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(group.category, fontWeight = FontWeight.Bold)
                                    Text("${group.entries.size} transaction${if (group.entries.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(money(-group.totalMinor, currency, signed = true), color = ExpenseRed, fontWeight = FontWeight.Bold)
                                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "Collapse" else "Expand")
                            }
                            if (expanded) {
                                Spacer(Modifier.height(8.dp))
                                HorizontalDivider()
                                group.entries.sortedWith(compareByDescending<ReportLine> { it.date }.thenByDescending { it.minuteOfDay ?: -1 }).forEach { line ->
                                    val time = line.minuteOfDay?.let { " • %02d:%02d".format(it / 60, it % 60) }.orEmpty()
                                    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.Top) {
                                        Column(Modifier.weight(1f)) {
                                            Text(reportLineDisplayName(line), fontWeight = FontWeight.SemiBold)
                                            Text(
                                                "${line.date.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}$time • ${line.scope}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(money(-amountOf(line), currency, signed = true), color = ExpenseRed, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(28.dp)) }
            }
        }
    }
}
