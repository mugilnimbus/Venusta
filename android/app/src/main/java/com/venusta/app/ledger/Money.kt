package com.venusta.app.ledger

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency

// Every stored amount is a whole number of hundredths of its currency, whatever the currency's own decimals. No amount is ever a floating-point number.

/**
 * Android's Currency.getInstance accepts any well-formed three-letter code, so the list of known currencies
 * is the ISO 4217 check on both Android and the JVM.
 */
private val knownCurrencies: Set<String> by lazy { Currency.getAvailableCurrencies().filter { it.defaultFractionDigits >= 0 }.mapTo(HashSet()) { it.currencyCode } }

/** The normalized ISO 4217 code, or null when it is not an ordinary currency. */
fun ledgerCurrencyCodeOrNull(raw: String): String? = raw.trim().uppercase().takeIf { it in knownCurrencies }

/** An amount for the screen, in the phone's own format. */
fun money(minor: Long, currencyCode: String, signed: Boolean = false): String {
    val currency = runCatching { Currency.getInstance(currencyCode) }.getOrDefault(Currency.getInstance("EUR"))
    // The ledger stores hundredths. Show the currency's own decimals (none for yen)
    // unless the amount really has hundredths, so nothing is hidden.
    val decimals = if (minor % 100 == 0L) currency.defaultFractionDigits.coerceIn(0, 2) else 2
    val formatter = NumberFormat.getCurrencyInstance().apply {
        this.currency = currency
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
    }
    val formatted = formatter.format(BigDecimal.valueOf(minor, 2).abs())
    return when {
        signed && minor > 0 -> "+$formatted"
        minor < 0 -> "-$formatted"
        else -> formatted
    }
}

/** Parses an entered amount; more than 2 decimals is rejected, never rounded (Issue #9). */
fun parseMinor(raw: String): Long? = runCatching {
    raw.trim().replace(',', '.').toBigDecimal()
        .movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
}.getOrNull()

/** An exact amount for an edit field, such as "10000000.00", never "1.0E7". */
fun minorInput(hundredths: Long): String = BigDecimal.valueOf(hundredths, 2).toPlainString()

fun minorInput(hundredths: Int): String = minorInput(hundredths.toLong())
