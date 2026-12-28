package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.ledger.ProposedLoanPayment
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.loanPaymentAccount
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ledger.runningEntryKind
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.Pill
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.LocalDate

data class LoanPaymentDraft(
    val amountMinor: Long,
    val principalMinor: Long,
    val interestMinor: Long,
    val account: String,
    val date: LocalDate,
    val note: String,
    val scheduledDueEpochDay: Long?,
    val accountAmountMinor: Long?,
    val kind: LoanEntryKind
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoanPaymentEditorSheet(
    loan: Loan,
    outstandingMinor: Long,
    /** What a new payment starts with. */
    proposed: ProposedLoanPayment,
    homeCurrency: String,
    accounts: List<FinancialAccount>,
    existing: LoanPayment? = null,
    scheduledDueDate: LocalDate? = null,
    onDismiss: () -> Unit,
    onSave: (LoanPaymentDraft) -> Unit
) {
    val draft = rememberEntryDraft("loan-payment", existing?.id, if (existing == null) "${loan.id}/${scheduledDueDate?.toEpochDay()}" else loan.id)
    val currencyCode = accounts.currencyOf(loan.account, homeCurrency)
    var total by draft.remember("total") { mutableStateOf(existing?.let { minorInput(it.amountMinor) } ?: proposed.amountMinor.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var principal by draft.remember("principal") { mutableStateOf(existing?.let { minorInput(it.principalMinor) } ?: proposed.principalMinor.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var interest by draft.remember("interest") { mutableStateOf(existing?.let { minorInput(it.interestMinor) } ?: proposed.interestMinor.takeIf { it > 0 }?.let { minorInput(it) } ?: "0") }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: loanPaymentAccount(loan, accounts)) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.epochDay) } ?: LocalDate.now()) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    val totalMinor = parseMinor(total); val principalMinor = parseMinor(principal); val interestMinor = parseMinor(interest)
    val accountAmount = rememberAccountAmount(draft, existing?.accountAmountMinor, totalMinor, currencyCode, accounts.currencyOf(account, homeCurrency))
    val running = loan.planType == LoanPlanType.OPEN
    var kind by draft.remember("kind") { mutableStateOf(existing?.kind ?: LoanEntryKind.REPAYMENT) }
    val moneyOut = (kind == LoanEntryKind.REPAYMENT) == (loan.direction == LoanDirection.BORROWED)
    val available = outstandingMinor + (existing?.principalMinor ?: 0L)
    val valid = totalMinor?.let { it > 0 } == true && accountAmount.complete && (running || principalMinor != null && interestMinor != null && principalMinor >= 0 && interestMinor >= 0 && principalMinor + interestMinor == totalMinor && principalMinor <= available)

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "Record loan payment" else "Edit loan payment",
            actionLabel = if (existing == null) totalMinor?.takeIf { it > 0 }?.let { "Save ${money(it, currencyCode)}" } ?: "Save payment" else "Save changes",
            actionEnabled = valid,
            onAction = { onSave(LoanPaymentDraft(totalMinor!!, if (running) totalMinor else principalMinor!!, if (running) 0L else interestMinor!!, account, date, note, existing?.scheduledDueEpochDay ?: scheduledDueDate?.toEpochDay(), accountAmount.minor, kind)) }
        ) {
            val accents = VenustaVisuals.accents
            Text(
                if (running) "${loan.counterparty} · ${loan.planType.label}" else "${loan.counterparty} · ${loan.planType.label} · ${money(available, currencyCode)} left" +
                    (scheduledDueDate?.let { " · due ${friendlyDate(it)}" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = accents.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
            if (running) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("I paid", moneyOut, { kind = runningEntryKind(loan, moneyOut = true) }, Modifier.weight(1f))
                Pill("I got money", !moneyOut, { kind = runningEntryKind(loan, moneyOut = false) }, Modifier.weight(1f))
            }
            // The parts follow the total, and each part follows the other, so they always add up.
            AmountHero(total, { value ->
                total = value
                val t = parseMinor(value) ?: return@AmountHero
                val i = (parseMinor(interest) ?: 0L).coerceAtMost(t)
                val p = (t - i).coerceAtMost(available)
                principal = minorInput(p); interest = minorInput(t - p)
            }, currencyCode, isError = total.isNotBlank() && (totalMinor ?: 0L) <= 0, focusOnOpen = existing == null && total.isBlank())
            DetailsGroup {
                if (!running) MoneyLine(Icons.Default.AccountBalance, "Principal", principal, { value ->
                    principal = value
                    val t = totalMinor; val p = parseMinor(value)
                    if (t != null && p != null && p <= t) interest = minorInput(t - p)
                }, currencyCode, isError = principalMinor == null || principalMinor > available, divider = false)
                if (!running) MoneyLine(Icons.Default.Percent, "Interest", interest, { value ->
                    interest = value
                    val t = totalMinor; val i = parseMinor(value)
                    if (t != null && i != null && i <= t) principal = minorInput(t - i)
                }, currencyCode, isError = interestMinor == null)
                AccountLine(if (moneyOut) "Paid from" else "Received into", accounts, account, divider = !running) { account = it }
                DateLine(date) { date = it }
                NoteLine(note, { note = it })
            }
            accountAmount.Lines(if (moneyOut) "Paid" else "Received")
            when {
                running -> EditorHint("This changes your account with ${loan.counterparty}. It is not spending or income.")
                principalMinor != null && principalMinor > available -> EditorHint("Principal is more than the ${money(available, currencyCode)} left.", error = true)
                totalMinor != null && principalMinor != null && interestMinor != null && principalMinor + interestMinor != totalMinor ->
                    EditorHint("Principal and interest must add up to the total.", error = true)
                else -> EditorHint("Interest counts as ${if (loan.direction == LoanDirection.BORROWED) "spending" else "income"}; principal only pays down the loan.")
            }
        }
    }
}
