package com.venusta.app.ui.entry

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CurrencyExchange
import androidx.compose.material.icons.filled.Payments
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import com.venusta.app.ledger.atRate
import com.venusta.app.ledger.exchangeRate
import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.parseMinor
import com.venusta.app.ledger.parseRate

/**
 * What an account really pays or receives for an entry in another currency. The user types that amount or the rate, and the
 * other one follows. Only the amount is saved, because the two amounts give the exact rate.
 */
internal class AccountAmount(
    private val text: MutableState<String>, private val typedRate: MutableState<String?>,
    private val entryMinor: Long?, private val entryCurrency: String, val currency: String
) {
    val needed = entryCurrency != currency
    val minor: Long? get() = parseMinor(text.value)?.takeIf { needed && it > 0 }
    val complete: Boolean get() = !needed || minor != null

    @Composable
    fun Lines(label: String) {
        if (!needed) return
        DetailsGroup {
            MoneyLine(Icons.Default.Payments, "$label ($currency)", text.value, { text.value = it; typedRate.value = null }, currency, isError = text.value.isNotBlank() && minor == null, divider = false)
            TextLine(
                Icons.Default.CurrencyExchange, "Rate: 1 $entryCurrency in $currency", typedRate.value ?: minor?.let { exchangeRate(entryMinor ?: 0L, it)?.toPlainString() }.orEmpty(),
                { typed -> typedRate.value = typed.replace(',', '.'); followRate() }, placeholder = "0.00", keyboardType = KeyboardType.Decimal,
                isError = typedRate.value.orEmpty().let { it.isNotBlank() && parseRate(it) == null }
            )
        }
        EditorHint("This account holds $currency. Enter the amount or the rate from the statement.")
    }

    fun followRate() {
        val rate = typedRate.value?.let(::parseRate) ?: return
        text.value = entryMinor?.let { atRate(it, rate) }?.let { minorInput(it) }.orEmpty()
    }

    fun clear() { text.value = ""; typedRate.value = null }
}

@Composable
internal fun rememberAccountAmount(draft: EntryDraft, savedMinor: Long?, entryMinor: Long?, entryCurrency: String, accountCurrency: String): AccountAmount {
    val text = draft.remember("accountAmount") { mutableStateOf(savedMinor?.let { minorInput(it) }.orEmpty()) }
    val typedRate = draft.remember("rate") { mutableStateOf<String?>(null) }
    var typedIn by draft.remember("accountAmountCurrency") { mutableStateOf(accountCurrency) }
    val amount = AccountAmount(text, typedRate, entryMinor, entryCurrency, accountCurrency)
    // An amount in one currency means nothing in another one.
    LaunchedEffect(accountCurrency) { if (typedIn != accountCurrency) { amount.clear(); typedIn = accountCurrency } }
    LaunchedEffect(entryMinor) { amount.followRate() }
    return amount
}
