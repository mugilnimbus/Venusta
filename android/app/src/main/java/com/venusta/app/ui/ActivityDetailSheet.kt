package com.venusta.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinanceState
import com.venusta.app.ledger.ActivityDetails
import com.venusta.app.ledger.DetailFact
import com.venusta.app.ledger.FinanceActivity
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.RecordChange
import com.venusta.app.ledger.activityDetails
import com.venusta.app.ledger.money
import com.venusta.app.ui.entry.DetailsGroup
import com.venusta.app.ui.entry.EditorHint
import com.venusta.app.ui.entry.EditorLabel
import com.venusta.app.ui.theme.IncomeGreen
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val entryDate = DateTimeFormatter.ofPattern("d MMMM yyyy")

/** One entry: its amount, its facts, and what is owed or worth today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailSheet(
    activity: FinanceActivity,
    state: FinanceState,
    onDismiss: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: () -> Unit,
    history: List<Pair<Long, RecordChange>> = emptyList()
) {
    val details = remember(activity, state) { activityDetails(activity, PersonalBook(state)) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                EntryHeader(activity, details)
                details.attention?.let { EditorHint(it, error = true) }
                details.groups.forEach { group ->
                    Column {
                        group.title?.let { EditorLabel(it) }
                        DetailsGroup {
                            group.facts.forEachIndexed { index, fact ->
                                if (index > 0) HorizontalDivider(Modifier.padding(start = 14.dp), color = VenustaVisuals.accents.glassEdge)
                                FactRow(fact)
                            }
                        }
                    }
                }
                RecordHistoryList(history)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onDelete, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DeleteOutline, null); Spacer(Modifier.width(6.dp)); Text("Delete")
                }
                if (onEdit != null) Button(onClick = onEdit, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Edit, null); Spacer(Modifier.width(6.dp)); Text("Edit")
                }
            }
        }
    }
}

@Composable
private fun EntryHeader(activity: FinanceActivity, details: ActivityDetails) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CategoryBadge(activityIcon(activity))
        Text(activity.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        FitText(
            money(details.amountMinor, details.currencyCode, signed = details.signed),
            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (details.signed && details.amountMinor > 0) IncomeGreen else MaterialTheme.colorScheme.onSurface
        )
        Text("${details.kind} · ${LocalDate.ofEpochDay(activity.epochDay).format(entryDate)}", style = MaterialTheme.typography.bodyMedium, color = VenustaVisuals.accents.muted)
    }
}

@Composable
private fun FactRow(fact: DetailFact) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.widthIn(max = 200.dp).padding(end = 16.dp)) {
            Text(fact.label, style = MaterialTheme.typography.bodyMedium, color = VenustaVisuals.accents.muted)
            if (fact.detail.isNotEmpty()) Text(fact.detail, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
        }
        Text(fact.value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End)
    }
}
