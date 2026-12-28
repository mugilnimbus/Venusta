package com.venusta.app.ui.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.venusta.app.ui.AuroraBackground
import com.venusta.app.ui.auroraGradient
import com.venusta.app.ui.glass
import com.venusta.app.ui.theme.VenustaVisuals

enum class AddTarget { PERSONAL, SCAN_INVOICE, SHARED_GROUP, EXPENSE_SET, TRANSFER, LOAN, SCHEDULED_PAYMENT, INVESTMENT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddMenuSheet(hasGroups: Boolean, hasExpenseSets: Boolean, onDismiss: () -> Unit, onSelect: (AddTarget) -> Unit) {
    val addScrollState = rememberScrollState()
    val accents = VenustaVisuals.accents
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = accents.background
    ) {
        Box {
            AuroraBackground(Modifier.matchParentSize())
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(addScrollState)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Add", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                // The three things people add most, one tap each.
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    AddQuickTile("Expense or income", Icons.AutoMirrored.Filled.ReceiptLong, Modifier.weight(1f)) { onSelect(AddTarget.PERSONAL) }
                    AddQuickTile("Scan an invoice", Icons.Default.DocumentScanner, Modifier.weight(1f)) { onSelect(AddTarget.SCAN_INVOICE) }
                    AddQuickTile("Move money", Icons.Default.SwapHoriz, Modifier.weight(1f)) { onSelect(AddTarget.TRANSFER) }
                }
                EditorLabel("Share")
                DetailsGroup {
                    AddRow("Shared group", if (hasGroups) "Split with friends" else "Make a group first", Icons.Default.Groups, hasGroups, divider = false) { onSelect(AddTarget.SHARED_GROUP) }
                    AddRow("Expense set", if (hasExpenseSets) "A trip, project or event" else "Make a set first", Icons.Default.FolderSpecial, hasExpenseSets) { onSelect(AddTarget.EXPENSE_SET) }
                }
                EditorLabel("Plan ahead")
                DetailsGroup {
                    AddRow("Loan", "Borrowed, lent, EMI or financed", Icons.Default.AccountBalance, divider = false) { onSelect(AddTarget.LOAN) }
                    AddRow("Scheduled payment", "Bills and subscriptions", Icons.Default.EventRepeat) { onSelect(AddTarget.SCHEDULED_PAYMENT) }
                }
                EditorLabel("Build wealth")
                DetailsGroup {
                    AddRow("Investment or startup", "Funds, shares, a business", Icons.AutoMirrored.Filled.TrendingUp, divider = false) { onSelect(AddTarget.INVESTMENT) }
                }
            }
        }
    }
}

/** A large glass tile with a glowing icon, for the most common things to add. */
@Composable
private fun AddQuickTile(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.clip(shape).glass(shape).clickable(onClick = onClick).padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(46.dp).background(auroraGradient(), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = Color.White)
        }
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, minLines = 2)
    }
}

/** One row in an Add group; muted and not tappable when it needs something made first. */
@Composable
private fun AddRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, divider: Boolean = true, onClick: () -> Unit) {
    val accents = VenustaVisuals.accents
    val alpha = if (enabled) 1f else .45f
    if (divider) HorizontalDivider(Modifier.padding(start = 60.dp), color = accents.glassEdge)
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha))
        Spacer(Modifier.width(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = accents.muted.copy(alpha = alpha))
        }
        if (enabled) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = accents.muted)
    }
}
