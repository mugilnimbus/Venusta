package com.venusta.app.ui.entry

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Calculate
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
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanInterestMode
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.ledger.LoanPreset
import com.venusta.app.ledger.agreedLoanPlan
import com.venusta.app.ledger.calculatedLoanPayment
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.deriveAnnualInterestBps
import com.venusta.app.ledger.historicalLoanPayments
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.loanProblem
import com.venusta.app.ledger.loanScheduleDates
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.monthsToRepay
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ledger.runningAccount
import com.venusta.app.ledger.smallestLoanPayment
import com.venusta.app.ledger.sumExact
import com.venusta.app.ui.EditorSheetContent
import com.venusta.app.ui.Pill
import com.venusta.app.ui.ProtectedEntrySheet
import com.venusta.app.ui.rememberEntryDraft
import com.venusta.app.ui.theme.VenustaVisuals
import java.time.LocalDate
import java.util.UUID

data class LoanDraft(val loan: Loan, val paidInstallments: Int, val availableCashMinor: Long)

/** A percentage as the user types it, in hundredths of a percent. */
internal fun parsePercent(text: String): Int? = text.toBigDecimalOrNull()?.movePointRight(2)?.toInt()?.takeIf { it in 0..1_000_000 }

/** What the user typed. Amounts stay text until they are read, so an unfinished number is never lost. */
@Stable
internal class LoanForm(draft: EntryDraft, state: FinanceState, existing: Loan?) {
    private val cards = state.financialAccounts.filter { it.active && it.type == FinancialAccountType.CREDIT_CARD }
    private val firstAccount = state.financialAccounts.firstOrNull { it.active }?.id ?: DEFAULT_BANK_ACCOUNT_ID
    private fun amount(minor: Long?) = minor?.takeIf { it > 0 }?.let { minorInput(it) }.orEmpty()

    var preset by draft.remember("preset") { mutableStateOf<LoanPreset?>(null) }
    /** The choices that the form changes as a whole. Its typed values are in the fields below. */
    var terms by draft.remember("terms") {
        mutableStateOf(existing ?: Loan("new", "", LoanDirection.BORROWED, 0, firstAccount, LocalDate.now().toEpochDay()))
    }
    var principal by draft.remember("principal") { mutableStateOf(amount(existing?.principalMinor)) }
    var downPayment by draft.remember("downPayment") { mutableStateOf(amount(existing?.downPaymentMinor)) }
    var balloon by draft.remember("balloon") { mutableStateOf(amount(existing?.balloonMinor)) }
    var rate by draft.remember("rate") { mutableStateOf(minorInput(existing?.annualInterestBps ?: 0)) }
    var months by draft.remember("months") { mutableStateOf((existing?.termMonths ?: 1).toString()) }
    var monthsEdited by draft.remember("monthsEdited") { mutableStateOf(existing != null) }
    var monthlyPayment by draft.remember("monthlyPayment") { mutableStateOf(amount(existing?.monthlyPaymentMinor)) }
    var start by draft.remember("start") { mutableStateOf(LocalDate.ofEpochDay(terms.startEpochDay)) }
    var firstDue by draft.remember("firstDue") { mutableStateOf(existing?.firstDueEpochDay?.let(LocalDate::ofEpochDay) ?: start.plusMonths(1)) }
    var paidInstallments by draft.remember("paidInstallments") { mutableStateOf("0") }
    var paidInstallmentsEdited by draft.remember("paidInstallmentsEdited") { mutableStateOf(existing != null) }
    var cashTreatmentEdited by draft.remember("cashTreatmentEdited") { mutableStateOf(existing != null) }
    var availableCash by draft.remember("availableCash") { mutableStateOf(amount(existing?.initialCashImpactMinor)) }
    var lenderBalance by draft.remember("lenderBalance") { mutableStateOf(existing?.reconciledBalanceMinor?.let { minorInput(it) }.orEmpty()) }
    var showOptions by draft.remember("showOptions") { mutableStateOf(false) }

    fun choose(chosen: LoanPreset) {
        preset = chosen
        val card = cards.firstOrNull()?.id.takeIf { chosen == LoanPreset.CARD_DEBT }
        terms = terms.copy(
            direction = if (chosen.lending) terms.direction else LoanDirection.BORROWED, purpose = chosen.purpose, planType = chosen.planType,
            interestBasis = LoanInterestBasis.REDUCING, dayCount = chosen.dayCount, unpaidInterest = chosen.unpaidInterest,
            interestMode = LoanInterestMode.KNOWN_RATE, rateChanges = emptyList(), fees = emptyList(), customRepayments = emptyList(),
            account = card ?: if (cards.any { it.id == terms.account }) firstAccount else terms.account
        )
        rate = if (chosen.interest && chosen != LoanPreset.OTHER) "" else "0"
        months = chosen.months.toString()
        monthsEdited = false
        monthlyPayment = ""
        balloon = ""
    }

    private val derived get() = terms.interestMode == LoanInterestMode.DERIVED_FROM_PAYMENT && ratesCanBeDerived
    val ratesCanBeDerived get() = terms.planType in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI) && terms.interestBasis == LoanInterestBasis.REDUCING
    val paymentIsEntered get() = terms.planType in setOf(LoanPlanType.MONTHLY, LoanPlanType.EMI, LoanPlanType.BALLOON)
    val annualInterestBps: Int? get() = if (derived) deriveAnnualInterestBps(parseMinor(principal) ?: 0L, parseMinor(monthlyPayment) ?: 0L, months.toIntOrNull() ?: 0) else parsePercent(rate)

    /** The loan as typed so far, or null while a needed number cannot be read. */
    fun loan(): Loan? {
        val amount = parseMinor(principal)?.takeIf { it > 0 } ?: return null
        val bps = annualInterestBps ?: return null
        val typedMonths = months.toIntOrNull() ?: return null
        val told = if (lenderBalance.isBlank()) null else parseMinor(lenderBalance) ?: return null
        val loan = terms.copy(
            principalMinor = amount, annualInterestBps = bps, termMonths = typedMonths, startEpochDay = start.toEpochDay(),
            firstDueEpochDay = firstDue.toEpochDay().takeIf { terms.planType != LoanPlanType.OPEN }, dueDay = firstDue.dayOfMonth,
            monthlyPaymentMinor = if (paymentIsEntered) parseMinor(monthlyPayment) ?: 0L else 0L,
            balloonMinor = if (terms.planType == LoanPlanType.BALLOON) parseMinor(balloon) ?: 0L else 0L,
            downPaymentMinor = parseMinor(downPayment) ?: 0L, reconciledBalanceMinor = told,
            interestMode = if (terms.interestMode == LoanInterestMode.DERIVED_FROM_PAYMENT && !ratesCanBeDerived) LoanInterestMode.KNOWN_RATE else terms.interestMode
        )
        return if (loan.planType == LoanPlanType.MONTHLY && !monthsEdited) loan.copy(termMonths = monthsToRepay(loan) ?: typedMonths) else loan
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoanEditorSheet(state: FinanceState, existing: Loan? = null, onDismiss: () -> Unit, onSave: (LoanDraft) -> Unit) {
    val draft = rememberEntryDraft("loan", existing?.id)
    val form = remember(draft) { LoanForm(draft, state, existing) }
    val accounts = state.financialAccounts
    val terms = form.terms
    val currency = accounts.currencyOf(terms.account, state.currencyCode)
    val loan = form.loan()
    val saved = existing?.let { item -> state.loans.firstOrNull { it.id == item.id } }
    val running = terms.planType == LoanPlanType.OPEN
    val friend = if (running && saved == null) runningAccount(state, terms.counterparty, currency) else null
    val today = LocalDate.now()
    val calculated = remember(loan) { loan?.takeIf { form.paymentIsEntered }?.let(::calculatedLoanPayment) ?: 0L }
    val plan = remember(loan) { loan?.takeIf { loanProblem(it) == null }?.let(::agreedLoanPlan).orEmpty() }
    val tooLow = loan?.let { smallestLoanPayment(it, saved) }
    val availableCashMinor = if (terms.cashTreatment == LoanCashTreatment.CURRENT_REMAINDER) parseMinor(form.availableCash) ?: 0L else loan?.principalMinor ?: 0L
    val paid = form.paidInstallments.toIntOrNull()
    val valid = loan != null && loanProblem(loan) == null && tooLow == null && paid != null && availableCashMinor in 0..loan.principalMinor
    val dueByToday = loan?.takeIf { it.planType.monthly }?.let { loanScheduleDates(it).count { due -> !due.isAfter(today) } } ?: 0

    LaunchedEffect(form.start, dueByToday, terms.planType) {
        if (existing != null) return@LaunchedEffect
        if (!form.paidInstallmentsEdited) form.paidInstallments = dueByToday.toString()
        if (!form.cashTreatmentEdited) form.terms = form.terms.copy(
            cashTreatment = if (form.start.isBefore(today) && !running) LoanCashTreatment.LIABILITY_ONLY else LoanCashTreatment.FULL_HISTORY
        )
    }

    ProtectedEntrySheet(onDismiss) {
        EditorSheetContent(
            draft = draft, editing = existing != null, onDismiss = onDismiss,
            title = if (existing == null) "New loan" else "Edit loan",
            actionLabel = if (existing != null) "Save changes" else loan?.let { "Add ${money(it.principalMinor, currency)}" } ?: "Add loan",
            actionEnabled = valid,
            onAction = { onSave(LoanDraft(loan!!, paid!!, availableCashMinor)) }
        ) {
            val borrowed = terms.direction == LoanDirection.BORROWED
            if (existing == null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoanPreset.entries.forEach { option -> Pill(option.label, form.preset == option, { form.choose(option) }) }
            }
            if (form.preset?.lending != false) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoanDirection.entries.forEach { option ->
                    Pill(option.label, terms.direction == option, {
                        form.terms = terms.copy(direction = option, purpose = if (option == LoanDirection.LENT) LoanPurpose.CASH else terms.purpose)
                    }, Modifier.weight(1f))
                }
            }
            AmountHero(form.principal, { form.principal = it }, currency, isError = form.principal.isNotBlank() && loan == null && (parseMinor(form.principal) ?: 0L) <= 0, focusOnOpen = false)
            EditorHint(
                when {
                    friend != null -> "This goes on your account with ${friend.counterparty}."
                    running -> "One account for everything between you and this person. It is not income or spending."
                    form.preset == LoanPreset.CARD_DEBT -> "This moves the debt from the card to a loan that you pay off. It is never counted twice."
                    terms.purpose == LoanPurpose.CASH -> "Money owed, not income or spending. Only interest and fees show in reports."
                    else -> "The financed amount is debt, not cash." + (loan?.let { " Purchase total ${money(it.principalMinor + it.downPaymentMinor, currency)}." } ?: "")
                }
            )
            DetailsGroup {
                TextLine(Icons.Default.Person, if (borrowed) "From" else "To", terms.counterparty, { form.terms = terms.copy(counterparty = it.take(120)) },
                    placeholder = if (running) "Friend or family" else "Lender, bank or person", divider = false)
                if (terms.purpose != LoanPurpose.CASH) MoneyLine(Icons.Default.Payments, "Down payment", form.downPayment, { form.downPayment = it }, currency)
                AccountLine(
                    if (form.preset == LoanPreset.CARD_DEBT) "Card" else if (terms.purpose != LoanPurpose.CASH || !borrowed) "Paid from" else "Received into", accounts, terms.account
                ) { form.terms = terms.copy(account = it) }
                DateLine(form.start, if (running) "Date" else "Start date") { selected ->
                    form.start = selected
                    if (existing == null || form.firstDue.isBefore(selected)) form.firstDue = selected.plusMonths(1)
                }
                if (running) NoteLine(terms.note, { form.terms = terms.copy(note = it) })
            }

            if (!running) {
                Repayment(form, loan, calculated, currency)
                when {
                    tooLow != null -> EditorHint("The payment does not cover the interest. The smallest one that works is ${money(tooLow, currency)}.", error = true)
                    plan.size > 1 -> EditorHint(
                        "${plan.size} payments, the last on ${friendlyDate(plan.last().date)} with ${money(plan.last().payment.amountMinor, currency)}. " +
                            "Interest in total: ${money(plan.sumExact { it.payment.interestMinor }, currency)}."
                    )
                    plan.size == 1 -> EditorHint("One payment of ${money(plan.single().payment.amountMinor, currency)} on ${friendlyDate(plan.single().date)}.")
                }
                TextButton(onClick = { form.showOptions = !form.showOptions }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (form.showOptions) "Fewer options" else "More options")
                }
                if (form.showOptions) LoanOptions(terms, form.start, accounts, currency) { form.terms = it }
                else if (form.preset == LoanPreset.MORTGAGE || terms.rateChanges.isNotEmpty()) DetailsGroup { RateChangeLines(terms, form.start, currency, divider = false) { form.terms = it } }
                TodaysMoney(form, state, loan, existing == null, dueByToday, currency)
            }
            // The first problem only shows once there is something to check.
            if (loan != null && terms.counterparty.isNotBlank()) loanProblem(loan)?.let { EditorHint(it, error = true) }
        }
    }
}

@Composable
private fun Repayment(form: LoanForm, loan: Loan?, calculatedMinor: Long, currency: String) {
    val terms = form.terms
    var addingCustom by remember { mutableStateOf(false) }
    EditorLabel("Repayment")
    DetailsGroup {
        OptionLine(Icons.Default.Repeat, "Plan", LoanPlanType.entries - LoanPlanType.OPEN, terms.planType, { it.label }, divider = false) { form.terms = terms.copy(planType = it) }
        if (terms.planType.monthly) TextLine(
            Icons.Default.DateRange, "Months", if (form.monthsEdited || terms.planType != LoanPlanType.MONTHLY) form.months else loan?.termMonths?.toString() ?: form.months,
            { form.months = it.filter(Char::isDigit).take(4); form.monthsEdited = true }, placeholder = "12", keyboardType = KeyboardType.Number, isError = form.months.toIntOrNull() == null
        )
        if (form.paymentIsEntered) MoneyLine(
            Icons.Default.Payments, "Monthly payment", form.monthlyPayment, { form.monthlyPayment = it }, currency,
            isError = terms.planType == LoanPlanType.MONTHLY && (parseMinor(form.monthlyPayment) ?: 0L) <= 0L,
            placeholder = if (terms.planType != LoanPlanType.MONTHLY && calculatedMinor > 0) minorInput(calculatedMinor) else "0.00"
        )
        if (terms.planType == LoanPlanType.BALLOON) MoneyLine(Icons.Default.Payments, "Left for the end", form.balloon, { form.balloon = it }, currency, isError = (parseMinor(form.balloon) ?: 0L) <= 0L)
        if (form.ratesCanBeDerived) OptionLine(Icons.Default.Percent, "Interest", LoanInterestMode.entries, terms.interestMode, { it.label }) { form.terms = terms.copy(interestMode = it) }
        if (terms.interestMode == LoanInterestMode.DERIVED_FROM_PAYMENT && form.ratesCanBeDerived) DetailLine(Icons.Default.Calculate, "Rate from payment") {
            LineValue(form.annualInterestBps?.let { "${minorInput(it)} %" } ?: "Payment too low", prompt = form.annualInterestBps == null)
        } else DetailLine(Icons.Default.Percent, "Yearly rate") {
            Box(Modifier.width(72.dp)) { LineField("Interest rate", form.rate, { form.rate = it }, "0.00", isError = parsePercent(form.rate) == null, keyboardType = KeyboardType.Decimal) }
            Text(" %", style = MaterialTheme.typography.bodyLarge, color = VenustaVisuals.accents.muted)
        }
        if (terms.planType == LoanPlanType.CUSTOM) {
            terms.customRepayments.sortedBy { it.dueEpochDay }.forEach { payment ->
                RemovableLine(Icons.Default.Event, friendlyDate(LocalDate.ofEpochDay(payment.dueEpochDay)), money(payment.amountMinor, currency), "Remove repayment") {
                    form.terms = terms.copy(customRepayments = terms.customRepayments - payment)
                }
            }
            DetailLine(Icons.Default.Add, "Add a repayment", onClick = { addingCustom = true }) {
                LineValue(if (terms.customRepayments.isEmpty()) "Needed" else "${terms.customRepayments.size} set", prompt = terms.customRepayments.isEmpty())
            }
        } else DateLine(form.firstDue, if (terms.planType == LoanPlanType.ONE_TIME) "Due" else "First due") { form.firstDue = it }
        OptionLine(Icons.Default.NotificationsActive, "Remind me", listOf(1, 3), terms.reminderDaysBefore, { if (it == 1) "1 day before" else "$it days before" }) { form.terms = terms.copy(reminderDaysBefore = it) }
    }
    if (addingCustom) DatedAmountDialog("Add custom repayment", "Expected payment", "Due date", form.firstDue, form.start, currency, onDismiss = { addingCustom = false }) { date, amount ->
        form.terms = terms.copy(customRepayments = terms.customRepayments + PlannedLoanPayment(UUID.randomUUID().toString(), date.toEpochDay(), amount))
        addingCustom = false
    }
}

@Composable
private fun TodaysMoney(form: LoanForm, state: FinanceState, loan: Loan?, isNew: Boolean, dueByToday: Int, currency: String) {
    val terms = form.terms
    val cash = terms.purpose == LoanPurpose.CASH
    val countPaid = isNew && terms.planType.monthly
    val left = remember(loan, form.paidInstallments) {
        loan?.takeIf { countPaid }?.let { loanOutstandingPrincipal(it, FinanceState(loans = listOf(it), loanPayments = historicalLoanPayments(it, form.paidInstallments.toIntOrNull() ?: 0))) }
    }
    EditorLabel("Today's money")
    DetailsGroup {
        OptionLine(
            Icons.Default.AccountBalanceWallet, "Cash effect", LoanCashTreatment.entries.filter { cash || it != LoanCashTreatment.CURRENT_REMAINDER },
            terms.cashTreatment, { it.label }, divider = false
        ) { form.terms = terms.copy(cashTreatment = it); form.cashTreatmentEdited = true }
        if (terms.cashTreatment == LoanCashTreatment.CURRENT_REMAINDER) MoneyLine(
            Icons.Default.Savings, "Still have", form.availableCash, { form.availableCash = it }, currency,
            isError = loan != null && (parseMinor(form.availableCash) ?: 0L) !in 0..loan.principalMinor
        )
        if (countPaid) TextLine(Icons.Default.TaskAlt, "Already paid", form.paidInstallments, {
            form.paidInstallments = it.filter(Char::isDigit).take(4); form.paidInstallmentsEdited = true
        }, placeholder = "0", keyboardType = KeyboardType.Number)
        if (form.start.isBefore(LocalDate.now()) || form.lenderBalance.isNotBlank()) MoneyLine(Icons.Default.Balance, "Lender says", form.lenderBalance, { form.lenderBalance = it }, currency, placeholder = "Optional")
        NoteLine(terms.note, { form.terms = terms.copy(note = it) })
    }
    EditorHint(
        when (terms.cashTreatment) {
            LoanCashTreatment.LIABILITY_ONLY -> if (cash) "Tracks the debt only; your cash today stays the same. Best for an older loan." else "Tracks the debt only; the old down payment is not taken again."
            LoanCashTreatment.CURRENT_REMAINDER -> "Adds only the borrowed cash you still have to ${state.financialAccounts.firstOrNull { it.id == terms.account }?.name ?: "the account"}."
            LoanCashTreatment.FULL_HISTORY -> if (cash) "Adds the full amount to the account and replays past repayments." else "Takes the down payment from the account now."
        } + if (countPaid) " $dueByToday instalment(s) were due by today" + (left?.let { "; about ${money(it, currency)} left." } ?: ".") else ""
    )
}

/** A dated amount that the user can take away again. */
@Composable
internal fun RemovableLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, removeLabel: String, divider: Boolean = true, onRemove: () -> Unit) {
    DetailLine(icon, label, divider = divider) {
        LineValue(value)
        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Close, removeLabel, Modifier.size(18.dp)) }
    }
}

/** Asks for one amount and one day, not before [earliest]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DatedAmountDialog(
    title: String, amountLabel: String, dateLabel: String, first: LocalDate, earliest: LocalDate, currency: String,
    onDismiss: () -> Unit, extra: @Composable ColumnScope.() -> Unit = {}, onAdd: (LocalDate, Long) -> Unit
) {
    var date by remember { mutableStateOf(first) }
    var amount by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {}, title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(amount, { amount = cleanAmountInput(it) }, label = { Text(amountLabel) }, prefix = { Text("$currency ") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
            DateSelector(dateLabel, date, { date = it })
            extra()
        } },
        confirmButton = { TextButton(enabled = (parseMinor(amount) ?: 0L) > 0 && !date.isBefore(earliest), onClick = { onAdd(date, parseMinor(amount)!!) }) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
