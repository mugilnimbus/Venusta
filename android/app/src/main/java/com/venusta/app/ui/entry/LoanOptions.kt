package com.venusta.app.ui.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RequestQuote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.LoanRateChange
import com.venusta.app.data.UnpaidInterest
import com.venusta.app.ledger.currencyOf
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import com.venusta.app.ledger.parseMinor
import java.time.LocalDate
import java.util.UUID

/** The choices that most loans never need: how the lender counts interest, rate changes and fees. */
@Composable
internal fun LoanOptions(terms: Loan, start: LocalDate, accounts: List<FinancialAccount>, currency: String, onChange: (Loan) -> Unit) {
    var addingFee by remember { mutableStateOf(false) }
    val flat = terms.interestBasis == LoanInterestBasis.FLAT
    EditorLabel("How the lender counts")
    DetailsGroup {
        OptionLine(Icons.Default.Functions, "Interest on", LoanInterestBasis.entries, terms.interestBasis, { it.label }, divider = false) {
            // A flat rate is agreed once for the whole term.
            onChange(if (it == LoanInterestBasis.FLAT) terms.copy(interestBasis = it, unpaidInterest = UnpaidInterest.SEPARATE, rateChanges = emptyList()) else terms.copy(interestBasis = it))
        }
        OptionLine(Icons.Default.CalendarMonth, "Days", LoanDayCount.entries, terms.dayCount, { it.label }) { onChange(terms.copy(dayCount = it)) }
        if (!flat) OptionLine(Icons.Default.Layers, "Unpaid interest", UnpaidInterest.entries, terms.unpaidInterest, { it.label }) { onChange(terms.copy(unpaidInterest = it)) }
        if (terms.direction == LoanDirection.BORROWED) OptionLine(Icons.Default.Category, "Used for", LoanPurpose.entries, terms.purpose, { it.label }) { onChange(terms.copy(purpose = it)) }
        if (!flat) RateChangeLines(terms, start, currency, onChange = onChange)
        terms.fees.sortedBy { it.epochDay }.forEach { fee ->
            RemovableLine(
                Icons.Default.RequestQuote, "Fee, ${friendlyDate(LocalDate.ofEpochDay(fee.epochDay))}",
                "${money(fee.amountMinor, currency)} ${if (fee.account == null) "on the loan" else "paid"}", "Remove fee"
            ) { onChange(terms.copy(fees = terms.fees - fee)) }
        }
        DetailLine(Icons.Default.Add, "Add a fee", onClick = { addingFee = true }) { LineValue("Optional", prompt = true) }
    }
    if (addingFee) {
        var account by remember { mutableStateOf<String?>(null) }
        DatedAmountDialog("Add a fee", "Fee", "Date", start, start, currency, onDismiss = { addingFee = false }, extra = {
            val sources = listOf<String?>(null) + accounts.filter { it.active && accounts.currencyOf(it.id, currency) == currency }.map { it.id }
            DetailsGroup {
                OptionLine(Icons.Default.RequestQuote, "Paid", sources, account, { id -> id?.let { "from ${accounts.first { it.id == id }.name}" } ?: "Added to the loan" }, divider = false) { account = it }
            }
        }) { date, amount ->
            onChange(terms.copy(fees = terms.fees + LoanFee(UUID.randomUUID().toString(), date.toEpochDay(), amount, account)))
            addingFee = false
        }
    }
}

/** Every new rate of the loan, and a row to add one. */
@Composable
internal fun RateChangeLines(terms: Loan, start: LocalDate, currency: String, divider: Boolean = true, onChange: (Loan) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    terms.rateChanges.sortedBy { it.epochDay }.forEachIndexed { index, change ->
        RemovableLine(
            Icons.AutoMirrored.Filled.TrendingUp, "From ${friendlyDate(LocalDate.ofEpochDay(change.epochDay))}",
            "${minorInput(change.annualInterestBps)} %" + change.monthlyPaymentMinor?.let { ", ${money(it, currency)}" }.orEmpty(), "Remove rate change", divider = divider || index > 0
        ) { onChange(terms.copy(rateChanges = terms.rateChanges - change)) }
    }
    DetailLine(Icons.Default.Add, "Add a rate change", divider = divider || terms.rateChanges.isNotEmpty(), onClick = { adding = true }) { LineValue("Optional", prompt = true) }
    if (adding) RateChangeDialog(start, currency, onDismiss = { adding = false }) { change ->
        onChange(terms.copy(rateChanges = terms.rateChanges.filterNot { it.epochDay == change.epochDay } + change))
        adding = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RateChangeDialog(start: LocalDate, currency: String, onDismiss: () -> Unit, onAdd: (LoanRateChange) -> Unit) {
    var date by remember { mutableStateOf(maxOf(start, LocalDate.now())) }
    var rate by remember { mutableStateOf("") }
    var payment by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {}, title = { Text("New interest rate") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(rate, { rate = cleanAmountInput(it) }, label = { Text("Yearly rate") }, suffix = { Text("%") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
            DateSelector("Starts on", date, { date = it })
            OutlinedTextField(
                payment, { payment = cleanAmountInput(it) }, label = { Text("New payment (optional)") }, prefix = { Text("$currency ") },
                supportingText = { Text("Empty: Venusta calculates it, and the last date stays.") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true
            )
        } },
        confirmButton = { TextButton(enabled = parsePercent(rate) != null && !date.isBefore(start), onClick = { onAdd(LoanRateChange(date.toEpochDay(), parsePercent(rate)!!, parseMinor(payment)?.takeIf { it > 0 })) }) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
