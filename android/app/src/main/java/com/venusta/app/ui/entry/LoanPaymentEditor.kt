package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.ledger.calculateEmiPaymentMinor
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.EditorSheetContent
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
    val accountAmountMinor: Long?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoanPaymentEditorSheet(
    loan: Loan,
    outstandingMinor: Long,
    homeCurrency: String,
    accounts: List<FinancialAccount>,
    existing: LoanPayment? = null,
    scheduledDueDate: LocalDate? = null,
    suggestedAmountMinor: Long? = null,
    suggestedInterestMinor: Long? = null,
    onDismiss: () -> Unit,
    onSave: (LoanPaymentDraft) -> Unit
) {
    val draft = rememberEntryDraft("loan-payment", existing?.id, if (existing == null) "${loan.id}/${scheduledDueDate?.toEpochDay()}" else loan.id)
    val currencyCode = accounts.currencyOf(loan.account, homeCurrency)
    val monthlyInterest = (suggestedInterestMinor
        ?: kotlin.math.round(outstandingMinor * (loan.annualInterestBps / 10_000.0 / 12.0)).toLong()).coerceAtLeast(0)
    val suggestedTotal = when (loan.planType) {
        LoanPlanType.EMI -> (loan.monthlyPaymentMinor.takeIf { it > 0 }
            ?: calculateEmiPaymentMinor(loan.principalMinor, loan.annualInterestBps, loan.termMonths)).coerceAtMost(outstandingMinor + monthlyInterest)
        LoanPlanType.MONTHLY -> loan.monthlyPaymentMinor.coerceAtMost(outstandingMinor + monthlyInterest)
        LoanPlanType.ONE_TIME -> outstandingMinor + monthlyInterest
        LoanPlanType.CUSTOM -> suggestedAmountMinor ?: 0L
    }
    val suggestedPrincipal = (suggestedTotal - monthlyInterest).coerceIn(0, outstandingMinor)
    var total by draft.remember("total") { mutableStateOf(existing?.let { minorInput(it.amountMinor) } ?: suggestedTotal.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var principal by draft.remember("principal") { mutableStateOf(existing?.let { minorInput(it.principalMinor) } ?: suggestedPrincipal.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var interest by draft.remember("interest") { mutableStateOf(existing?.let { minorInput(it.interestMinor) } ?: monthlyInterest.takeIf { it > 0 }?.let { minorInput(it) } ?: "0") }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: loan.account) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.epochDay) } ?: LocalDate.now()) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    val totalMinor = parseMinor(total); val principalMinor = parseMinor(principal); val interestMinor = parseMinor(interest)
    val accountAmount = rememberAccountAmount(draft, existing?.accountAmountMinor, totalMinor, currencyCode, accounts.currencyOf(account, homeCurrency))
    val available = outstandingMinor + (existing?.principalMinor ?: 0L)
    val valid = totalMinor?.let { it > 0 } == true && principalMinor != null && interestMinor != null && principalMinor >= 0 && interestMinor >= 0 && principalMinor + interestMinor == totalMinor && principalMinor <= available && accountAmount.complete

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "Record loan payment" else "Edit loan payment",
            actionLabel = if (existing == null) totalMinor?.takeIf { it > 0 }?.let { "Save ${money(it, currencyCode)}" } ?: "Save payment" else "Save changes",
            actionEnabled = valid,
            onAction = { onSave(LoanPaymentDraft(totalMinor!!, principalMinor!!, interestMinor!!, account, date, note, existing?.scheduledDueEpochDay ?: scheduledDueDate?.toEpochDay(), accountAmount.minor)) }
        ) {
            val accents = VenustaVisuals.accents
            Text(
                "${loan.counterparty} · ${loan.planType.label} · ${money(available, currencyCode)} left" +
                    (scheduledDueDate?.let { " · due ${friendlyDate(it)}" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = accents.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
            // The parts follow the total, and each part follows the other, so they always add up.
            AmountHero(total, { value ->
                total = value
                val t = parseMinor(value) ?: return@AmountHero
                val i = (parseMinor(interest) ?: 0L).coerceAtMost(t)
                val p = (t - i).coerceAtMost(available)
                principal = minorInput(p); interest = minorInput(t - p)
            }, currencyCode, isError = total.isNotBlank() && (totalMinor ?: 0L) <= 0, focusOnOpen = existing == null && total.isBlank())
            DetailsGroup {
                MoneyLine(Icons.Default.AccountBalance, "Principal", principal, { value ->
                    principal = value
                    val t = totalMinor; val p = parseMinor(value)
                    if (t != null && p != null && p <= t) interest = minorInput(t - p)
                }, currencyCode, isError = principalMinor == null || principalMinor > available, divider = false)
                MoneyLine(Icons.Default.Percent, "Interest", interest, { value ->
                    interest = value
                    val t = totalMinor; val i = parseMinor(value)
                    if (t != null && i != null && i <= t) principal = minorInput(t - i)
                }, currencyCode, isError = interestMinor == null)
                AccountLine(if (loan.direction == LoanDirection.BORROWED) "Paid from" else "Received into", accounts, account) { account = it }
                DateLine(date) { date = it }
                NoteLine(note, { note = it })
            }
            accountAmount.Lines(if (loan.direction == LoanDirection.BORROWED) "Paid" else "Received")
            when {
                principalMinor != null && principalMinor > available -> EditorHint("Principal is more than the ${money(available, currencyCode)} left.", error = true)
                totalMinor != null && principalMinor != null && interestMinor != null && principalMinor + interestMinor != totalMinor ->
                    EditorHint("Principal and interest must add up to the total.", error = true)
                else -> EditorHint("Interest counts as ${if (loan.direction == LoanDirection.BORROWED) "spending" else "income"}; principal only pays down the loan.")
            }
        }
    }
}
