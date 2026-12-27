package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate

@Composable
fun TransferDialog(accounts: List<FinancialAccount>, existing: AccountTransfer? = null, currencyCode: String = "EUR", onDismiss: () -> Unit, onSave: (Long, String, String, LocalDate, String, Long?) -> Unit) {
    val draft = rememberEntryDraft("transfer", existing?.id)
    var amount by draft.remember("amount") { mutableStateOf(existing?.let { minorInput(it.amountMinor) }.orEmpty()) }
    val active = accounts.filter { it.active }
    var from by draft.remember("from") { mutableStateOf(existing?.fromAccount ?: active.firstOrNull()?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    var to by draft.remember("to") { mutableStateOf(existing?.toAccount ?: active.drop(1).firstOrNull()?.id ?: DEFAULT_CASH_ACCOUNT_ID) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.epochDay) } ?: LocalDate.now()) }
    var received by draft.remember("received") { mutableStateOf(existing?.receivedMinor?.let { minorInput(it) }.orEmpty()) }
    fun currencyOf(id: String) = accounts.firstOrNull { it.id == id }?.currencyCode ?: currencyCode
    val sentIn = currencyOf(from)
    val receivedIn = currencyOf(to)
    val crossCurrency = sentIn != receivedIn
    val validAmount = parseMinor(amount)?.let { it > 0 } == true
    val receivedMinor = parseMinor(received)?.takeIf { it > 0 }
    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "Move money" else "Edit transfer",
            actionLabel = when {
                existing != null -> "Save changes"
                validAmount -> "Move ${money(parseMinor(amount)!!, sentIn)}"
                else -> "Move"
            },
            actionEnabled = validAmount && from != to && (!crossCurrency || receivedMinor != null),
            onAction = { onSave(parseMinor(amount)!!, from, to, date, note, receivedMinor.takeIf { crossCurrency }); onDismiss() }
        ) {
            AmountHero(amount, { amount = it }, sentIn, isError = amount.isNotBlank() && !validAmount, focusOnOpen = existing == null && amount.isBlank())
            EditorHint(
                if (from == to) "Pick two different accounts." else "Moves money between your accounts. It is not income or spending.",
                error = from == to
            )
            DetailsGroup {
                AccountLine("From", accounts, from, divider = false) { from = it }
                Box {
                    AccountLine("To", accounts, to) { to = it }
                    // Swap sits on the divider between the two accounts.
                    FilledTonalIconButton(
                        onClick = { val old = from; from = to; to = old },
                        modifier = Modifier.align(Alignment.TopCenter).offset(y = (-18).dp).size(36.dp)
                    ) { Icon(Icons.Default.SwapVert, "Swap accounts", Modifier.size(18.dp)) }
                }
                DateLine(date) { date = it }
                NoteLine(note, { note = it })
            }
            if (crossCurrency) {
                OutlinedTextField(
                    received, { received = it }, label = { Text("Amount received in $receivedIn") },
                    supportingText = {
                        val sent = parseMinor(amount)?.takeIf { it > 0 }
                        Text(if (sent != null && receivedMinor != null) "Rate: 1 $sentIn = ${java.math.BigDecimal.valueOf(receivedMinor).divide(java.math.BigDecimal.valueOf(sent), 6, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()} $receivedIn"
                        else "The accounts hold different currencies. Enter what arrived, from the statement.")
                    },
                    isError = received.isNotBlank() && receivedMinor == null,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
