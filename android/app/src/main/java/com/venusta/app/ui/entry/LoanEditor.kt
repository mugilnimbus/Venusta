package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanInterestMode
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.ledger.calculateEmiPaymentMinor
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.deriveAnnualInterestBps
import com.venusta.app.ledger.historicalLoanPayments
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.loanScheduleDates
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.Pill
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.LocalDate
import java.util.UUID

data class LoanDraft(
    val counterparty: String,
    val direction: LoanDirection,
    val principalMinor: Long,
    val account: String,
    val startDate: LocalDate,
    val planType: LoanPlanType,
    val annualInterestBps: Int,
    val termMonths: Int,
    val dueDay: Int,
    val monthlyPaymentMinor: Long,
    val note: String,
    val firstDueDate: LocalDate,
    val reminderDaysBefore: Int,
    val customRepayments: List<PlannedLoanPayment>,
    val paidInstallments: Int,
    val cashTreatment: LoanCashTreatment,
    val currentlyAvailableCashMinor: Long,
    val reconciledBalanceMinor: Long?,
    val purpose: LoanPurpose,
    val downPaymentMinor: Long,
    val interestMode: LoanInterestMode
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoanEditorSheet(homeCurrency: String, accounts: List<FinancialAccount>, existing: Loan? = null, onDismiss: () -> Unit, onSave: (LoanDraft) -> Unit) {
    val draft = rememberEntryDraft("loan", existing?.id)
    var counterparty by draft.remember("counterparty") { mutableStateOf(existing?.counterparty.orEmpty()) }
    var direction by draft.remember("direction") { mutableStateOf(existing?.direction ?: LoanDirection.BORROWED) }
    var principal by draft.remember("principal") { mutableStateOf(existing?.let { minorInput(it.principalMinor) }.orEmpty()) }
    var account by draft.remember("account") { mutableStateOf(existing?.account ?: accounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID) }
    var purpose by draft.remember("purpose") { mutableStateOf(existing?.purpose ?: LoanPurpose.CASH) }
    var downPayment by draft.remember("downPayment") { mutableStateOf(existing?.downPaymentMinor?.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var plan by draft.remember("plan") { mutableStateOf(existing?.planType ?: LoanPlanType.ONE_TIME) }
    var interestMode by draft.remember("interestMode") { mutableStateOf(existing?.interestMode ?: LoanInterestMode.KNOWN_RATE) }
    var apr by draft.remember("apr") { mutableStateOf(existing?.let { minorInput(it.annualInterestBps) } ?: "0") }
    var months by draft.remember("months") { mutableStateOf(existing?.termMonths?.toString() ?: "1") }
    var monthlyPayment by draft.remember("monthlyPayment") { mutableStateOf(existing?.monthlyPaymentMinor?.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()) }
    var date by draft.remember("date") { mutableStateOf(existing?.let { LocalDate.ofEpochDay(it.startEpochDay) } ?: LocalDate.now()) }
    var firstDueDate by draft.remember("firstDueDate") {
        mutableStateOf(existing?.firstDueEpochDay?.let(LocalDate::ofEpochDay) ?: (existing?.let { LocalDate.ofEpochDay(it.startEpochDay).plusMonths(1) } ?: LocalDate.now().plusMonths(1)))
    }
    var reminderDays by draft.remember("reminderDays") { mutableIntStateOf(existing?.reminderDaysBefore ?: 1) }
    var paidInstallments by draft.remember("paidInstallments") { mutableStateOf("0") }
    var paidInstallmentsEdited by draft.remember("paidInstallmentsEdited") { mutableStateOf(existing != null) }
    var customRepayments by draft.remember("customRepayments") { mutableStateOf(existing?.customRepayments.orEmpty()) }
    var addingCustom by draft.remember("addingCustom") { mutableStateOf(false) }
    var note by draft.remember("note") { mutableStateOf(existing?.note.orEmpty()) }
    var cashTreatment by draft.remember("cashTreatment") { mutableStateOf(existing?.cashTreatment ?: LoanCashTreatment.FULL_HISTORY) }
    var cashTreatmentEdited by draft.remember("cashTreatmentEdited") { mutableStateOf(existing != null) }
    var availableCash by draft.remember("availableCash") {
        mutableStateOf(existing?.initialCashImpactMinor?.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty())
    }
    var reconciledBalance by draft.remember("reconciledBalance") {
        mutableStateOf(existing?.reconciledBalanceMinor?.let { minorInput(it) }.orEmpty())
    }
    var monthlyPaymentEdited by draft.remember("monthlyPaymentEdited") { mutableStateOf(existing != null && existing.monthlyPaymentMinor > 0) }
    val currencyCode = accounts.currencyOf(account, homeCurrency)
    val principalMinor = parseMinor(principal)
    val enteredAnnualBps = apr.toBigDecimalOrNull()?.movePointRight(2)?.toInt()
    val term = months.toIntOrNull()
    val due = firstDueDate.dayOfMonth
    val fixedPayment = parseMinor(monthlyPayment) ?: 0L
    val derivedAnnualBps = if (principalMinor != null && term != null) deriveAnnualInterestBps(principalMinor, fixedPayment, term) else null
    val annualBps = when (interestMode) {
        LoanInterestMode.DERIVED_FROM_PAYMENT -> derivedAnnualBps
        LoanInterestMode.KNOWN_RATE, LoanInterestMode.VARIABLE_RATE -> enteredAnnualBps
    }
    val availableCashMinor = parseMinor(availableCash) ?: 0L
    val reconciledBalanceMinor = if (reconciledBalance.isBlank()) null else parseMinor(reconciledBalance)
    val downPaymentMinor = parseMinor(downPayment) ?: 0L
    val valid = counterparty.isNotBlank() && principalMinor?.let { it > 0 } == true &&
        annualBps != null && annualBps in 0..1_000_000 && term != null && term in 1..1_200 &&
        due in 1..31 && (plan !in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI) || fixedPayment > 0) &&
        !firstDueDate.isBefore(date) && (plan != LoanPlanType.CUSTOM || customRepayments.isNotEmpty()) &&
        paidInstallments.toIntOrNull()?.let { it in 0..1_200 } == true &&
        (cashTreatment != LoanCashTreatment.CURRENT_REMAINDER || (availableCashMinor in 0..principalMinor)) &&
        (reconciledBalance.isBlank() || reconciledBalanceMinor?.let { it >= 0 } == true) && downPaymentMinor >= 0 &&
        (purpose == LoanPurpose.CASH || (direction == LoanDirection.BORROWED && cashTreatment != LoanCashTreatment.CURRENT_REMAINDER))
    val emi = if (principalMinor != null && annualBps != null && term != null) calculateEmiPaymentMinor(principalMinor, annualBps, term) else 0L
    val previewLoan = if (principalMinor != null && annualBps != null && term != null) Loan(
        id = existing?.id ?: "preview", counterparty = counterparty.ifBlank { "Lender" }, direction = direction,
        principalMinor = principalMinor, account = account, startEpochDay = date.toEpochDay(), planType = plan,
        annualInterestBps = annualBps, termMonths = term, dueDay = due, monthlyPaymentMinor = fixedPayment,
        firstDueEpochDay = firstDueDate.toEpochDay(), customRepayments = customRepayments,
        cashTreatment = cashTreatment, initialCashImpactMinor = if (purpose == LoanPurpose.CASH) when (cashTreatment) {
            LoanCashTreatment.FULL_HISTORY -> principalMinor
            LoanCashTreatment.LIABILITY_ONLY -> 0L
            LoanCashTreatment.CURRENT_REMAINDER -> availableCashMinor
        } else 0L,
        purpose = purpose, downPaymentMinor = downPaymentMinor,
        initialAccountChangeMinor = if (purpose != LoanPurpose.CASH) {
            if (cashTreatment == LoanCashTreatment.FULL_HISTORY) -downPaymentMinor else 0L
        } else if (direction == LoanDirection.BORROWED) when (cashTreatment) {
            LoanCashTreatment.FULL_HISTORY -> principalMinor
            LoanCashTreatment.LIABILITY_ONLY -> 0L
            LoanCashTreatment.CURRENT_REMAINDER -> availableCashMinor
        } else -when (cashTreatment) {
            LoanCashTreatment.FULL_HISTORY -> principalMinor
            LoanCashTreatment.LIABILITY_ONLY -> 0L
            LoanCashTreatment.CURRENT_REMAINDER -> availableCashMinor
        }
    ) else null
    val dueByToday = previewLoan?.let { loanScheduleDates(it).count { dueDate -> !dueDate.isAfter(LocalDate.now()) } } ?: 0
    val confirmedPaid = paidInstallments.toIntOrNull() ?: 0
    val estimatedRemaining = previewLoan?.let { loan ->
        val payments = historicalLoanPayments(loan, confirmedPaid)
        loanOutstandingPrincipal(loan, FinanceState(loans = listOf(loan), loanPayments = payments))
    }

    LaunchedEffect(date, firstDueDate, plan, term, existing) {
        if (existing == null && !paidInstallmentsEdited && plan in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI)) {
            paidInstallments = dueByToday.toString()
        }
        if (existing == null && !cashTreatmentEdited) {
            cashTreatment = if (date.isBefore(LocalDate.now())) LoanCashTreatment.LIABILITY_ONLY else LoanCashTreatment.FULL_HISTORY
        }
    }
    LaunchedEffect(direction) {
        if (direction == LoanDirection.LENT) purpose = LoanPurpose.CASH
    }
    LaunchedEffect(purpose) {
        if (purpose != LoanPurpose.CASH && cashTreatment == LoanCashTreatment.CURRENT_REMAINDER) {
            cashTreatment = if (date.isBefore(LocalDate.now())) LoanCashTreatment.LIABILITY_ONLY else LoanCashTreatment.FULL_HISTORY
        }
    }
    LaunchedEffect(plan) {
        if (plan !in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI) && interestMode == LoanInterestMode.DERIVED_FROM_PAYMENT) {
            interestMode = LoanInterestMode.KNOWN_RATE
        }
    }
    LaunchedEffect(emi, plan, existing) {
        if (plan == LoanPlanType.EMI && !monthlyPaymentEdited && emi > 0) {
            monthlyPayment = minorInput(emi)
        }
    }

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "New loan" else "Edit loan",
            actionLabel = if (existing == null) principalMinor?.takeIf { it > 0 }?.let { "Add ${money(it, currencyCode)} loan" } ?: "Add loan" else "Save changes",
            actionEnabled = valid,
            onAction = {
                onSave(LoanDraft(counterparty, direction, principalMinor!!, account, date, plan, annualBps!!, term!!, due, fixedPayment, note, firstDueDate, reminderDays, customRepayments, paidInstallments.toInt(), cashTreatment, availableCashMinor, reconciledBalanceMinor, purpose, downPaymentMinor, interestMode))
            }
        ) {
            val borrowed = direction == LoanDirection.BORROWED
            val monthlyPlan = plan == LoanPlanType.EMI || plan == LoanPlanType.MONTHLY
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoanDirection.entries.forEach { option -> Pill(option.label, direction == option, { direction = option }, Modifier.weight(1f)) }
            }
            AmountHero(principal, { principal = it }, currencyCode, isError = principal.isNotBlank() && principalMinor?.let { it > 0 } != true, focusOnOpen = existing == null && principal.isBlank())
            EditorHint(
                if (purpose == LoanPurpose.CASH) "Money owed, not income or spending. Only interest shows in reports."
                else "The financed amount is debt, not cash." + (principalMinor?.let { " Purchase total ${money(it + downPaymentMinor, currencyCode)}." } ?: "")
            )
            DetailsGroup {
                TextLine(Icons.Default.Person, if (borrowed) "From" else "To", counterparty, { counterparty = it.take(120) }, placeholder = if (borrowed) "Friend, lender or bank" else "Person or organisation", divider = false)
                if (borrowed) OptionLine(Icons.Default.Category, "Loan type", LoanPurpose.entries, purpose, { it.label }) { purpose = it }
                if (purpose != LoanPurpose.CASH) MoneyLine(Icons.Default.Payments, "Down payment", downPayment, { downPayment = it }, currencyCode)
                AccountLine(if (purpose != LoanPurpose.CASH) "Paid from" else if (borrowed) "Received into" else "Paid from", accounts, account) { account = it }
                DateLine(date, "Start date") { selected ->
                    date = selected
                    if (existing == null || firstDueDate.isBefore(selected)) firstDueDate = selected.plusMonths(1)
                }
            }

            EditorLabel("Repayment")
            DetailsGroup {
                OptionLine(Icons.Default.Repeat, "Plan", LoanPlanType.entries, plan, { it.label }, divider = false) { plan = it }
                if (monthlyPlan) {
                    TextLine(Icons.Default.DateRange, "Months", months, { months = it.filter(Char::isDigit).take(4) }, placeholder = "12", keyboardType = KeyboardType.Number, isError = term == null || term !in 1..1_200)
                    MoneyLine(
                        Icons.Default.Payments, if (plan == LoanPlanType.EMI) "Monthly EMI" else "Monthly payment", monthlyPayment,
                        { monthlyPayment = it; monthlyPaymentEdited = true }, currencyCode, isError = fixedPayment <= 0,
                        placeholder = if (emi > 0) minorInput(emi) else "0.00"
                    )
                }
                OptionLine(
                    Icons.Default.Percent, "Interest",
                    LoanInterestMode.entries.filter { it != LoanInterestMode.DERIVED_FROM_PAYMENT || monthlyPlan },
                    interestMode, { it.label }
                ) { interestMode = it }
                if (interestMode != LoanInterestMode.DERIVED_FROM_PAYMENT) {
                    DetailLine(Icons.Default.Percent, if (interestMode == LoanInterestMode.VARIABLE_RATE) "Current rate" else "Annual rate") {
                        Box(Modifier.width(72.dp)) { LineField("Interest rate", apr, { apr = it }, "0", isError = enteredAnnualBps == null, keyboardType = KeyboardType.Decimal) }
                        Text(" %", style = MaterialTheme.typography.bodyLarge, color = VenustaVisuals.accents.muted)
                    }
                } else {
                    DetailLine(Icons.Default.Calculate, "Rate from payment") {
                        LineValue(derivedAnnualBps?.let { "${"%.2f".format(it / 100.0)} %" } ?: "Payment too low", prompt = derivedAnnualBps == null)
                    }
                }
                if (plan != LoanPlanType.CUSTOM) DateLine(firstDueDate, if (plan == LoanPlanType.ONE_TIME) "Due" else "First due") { firstDueDate = it }
                if (plan == LoanPlanType.CUSTOM) {
                    customRepayments.sortedBy { it.dueEpochDay }.forEach { payment ->
                        DetailLine(Icons.Default.Event, friendlyDate(LocalDate.ofEpochDay(payment.dueEpochDay))) {
                            LineValue(money(payment.amountMinor, currencyCode))
                            IconButton(onClick = { customRepayments = customRepayments.filterNot { it.id == payment.id } }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Close, "Remove repayment", Modifier.size(18.dp))
                            }
                        }
                    }
                    DetailLine(Icons.Default.Add, "Add a repayment", onClick = { addingCustom = true }) {
                        LineValue(if (customRepayments.isEmpty()) "Needed" else "${customRepayments.size} set", prompt = customRepayments.isEmpty())
                    }
                }
                OptionLine(Icons.Default.NotificationsActive, "Remind me", listOf(1, 3), reminderDays, { if (it == 1) "1 day before" else "$it days before" }) { reminderDays = it }
            }
            if (interestMode == LoanInterestMode.DERIVED_FROM_PAYMENT && derivedAnnualBps != null) {
                val totalRepayment = fixedPayment * (term ?: 0)
                EditorHint("${term ?: 0} × ${money(fixedPayment, currencyCode)} = ${money(totalRepayment, currencyCode)}; about ${money((totalRepayment - (principalMinor ?: 0)).coerceAtLeast(0), currencyCode)} in interest.")
            } else if (plan == LoanPlanType.EMI && emi > 0 && fixedPayment != emi) {
                EditorHint("Calculated EMI is ${money(emi, currencyCode)}. Keep the lender's exact amount if it differs.")
            }

            EditorLabel("Today's money")
            DetailsGroup {
                OptionLine(
                    Icons.Default.AccountBalanceWallet, "Cash effect",
                    LoanCashTreatment.entries.filter { purpose == LoanPurpose.CASH || it != LoanCashTreatment.CURRENT_REMAINDER },
                    cashTreatment, { it.label }, divider = false
                ) { cashTreatment = it; cashTreatmentEdited = true }
                if (cashTreatment == LoanCashTreatment.CURRENT_REMAINDER) {
                    MoneyLine(Icons.Default.Savings, "Still have", availableCash, { availableCash = it }, currencyCode, isError = principalMinor != null && availableCashMinor !in 0..principalMinor)
                }
                if (existing == null && monthlyPlan) {
                    TextLine(Icons.Default.TaskAlt, "Already paid", paidInstallments, { paidInstallments = it.filter(Char::isDigit).take(4); paidInstallmentsEdited = true }, placeholder = "0", keyboardType = KeyboardType.Number)
                }
                if (date.isBefore(LocalDate.now()) || existing?.reconciledBalanceMinor != null) {
                    MoneyLine(Icons.Default.Balance, "Lender says", reconciledBalance, { reconciledBalance = it }, currencyCode, placeholder = "Optional")
                }
                NoteLine(note, { note = it })
            }
            EditorHint(
                when (cashTreatment) {
                    LoanCashTreatment.LIABILITY_ONLY -> if (purpose == LoanPurpose.CASH) "Tracks the debt only; your cash today stays the same. Best for an older loan." else "Tracks the debt only; the old down payment is not taken again."
                    LoanCashTreatment.CURRENT_REMAINDER -> "Adds only the borrowed cash you still have to ${accounts.firstOrNull { it.id == account }?.name ?: "the account"}."
                    LoanCashTreatment.FULL_HISTORY -> if (purpose == LoanPurpose.CASH) "Adds the full amount to the account and replays past repayments." else "Takes the down payment from the account now."
                } + if (existing == null && monthlyPlan) " $dueByToday instalment(s) were due by today" + (estimatedRemaining?.let { "; about ${money(it, currencyCode)} left." } ?: ".") else ""
            )
        }
    }

    if (addingCustom) {
        var customDate by draft.remember("customDate") { mutableStateOf(firstDueDate) }
        var customAmount by draft.remember("customAmount") { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {}, title = { Text("Add custom repayment") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(customAmount, { customAmount = it }, label = { Text("Expected payment") }, prefix = { Text("$currencyCode ") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                DateSelector("Due date", customDate, { customDate = it })
            } },
            confirmButton = { TextButton(enabled = parseMinor(customAmount)?.let { it > 0 } == true && !customDate.isBefore(date), onClick = {
                customRepayments = customRepayments + PlannedLoanPayment(UUID.randomUUID().toString(), customDate.toEpochDay(), parseMinor(customAmount)!!)
                addingCustom = false
                customAmount = ""
            }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { addingCustom = false }) { Text("Cancel") } }
        )
    }
}
