package com.venusta.app

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.domain.CanonicalId
import com.venusta.app.domain.LedgerAccount
import com.venusta.app.domain.LedgerAccountClass
import com.venusta.app.domain.ledgerCurrencyCodeOrNull
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate

/**
 * Accounts in any currency (docs/MONEY_MODEL.md sections 2, 4 and 7; rules M-02, M-03, M-12).
 * Every amount stays in hundredths of its own currency (CurrencyUnit.ledger), so a conversion is a rate times an
 * amount, rounded half-even to hundredths of the target currency.
 */

/** The currency of the profile: the home currency for totals. */
fun homeCurrency(state: FinanceState): String = ledgerCurrencyCodeOrNull(state.currencyCode) ?: state.currencyCode

/** The currency an account holds: its own valid ISO 4217 code, or the home currency. */
fun accountCurrency(state: FinanceState, account: FinancialAccount?): String =
    account?.currencyCode?.let(::ledgerCurrencyCodeOrNull) ?: homeCurrency(state)

/** The currency of the account a record refers to (by ID, then name ignoring case); unknown references use the home currency. */
fun referenceCurrency(state: FinanceState, reference: String): String = accountCurrency(
    state,
    state.financialAccounts.firstOrNull { it.id == reference } ?: state.financialAccounts.firstOrNull { it.name.equals(reference, true) }
)

/**
 * What arrives in the destination account: the amount sent when both accounts hold the same currency, otherwise
 * [AccountTransfer.receivedMinor]. Null when the currencies differ and no received amount was entered: then the
 * transfer moves no money anywhere until it is completed.
 */
fun transferReceivedMinor(state: FinanceState, transfer: AccountTransfer): Long? =
    if (referenceCurrency(state, transfer.fromAccount) == referenceCurrency(state, transfer.toAccount)) transfer.amountMinor
    else transfer.receivedMinor?.takeIf { it > 0 }

/** The rate a transfer between currencies used: 1 sent unit = rate received units. Null for one currency or no received amount. */
fun transferRate(state: FinanceState, transfer: AccountTransfer): BigDecimal? {
    if (referenceCurrency(state, transfer.fromAccount) == referenceCurrency(state, transfer.toAccount)) return null
    val received = transfer.receivedMinor?.takeIf { it > 0 } ?: return null
    if (transfer.amountMinor <= 0) return null
    return BigDecimal.valueOf(received).divide(BigDecimal.valueOf(transfer.amountMinor), RATE_CONTEXT).stripTrailingZeros()
}

/** A positive decimal rate written with a dot, or null. */
fun parseRate(text: String): BigDecimal? =
    text.trim().takeIf { it.matches(Regex("""\d{1,12}(\.\d{1,12})?""")) }?.toBigDecimal()?.takeIf { it.signum() > 0 }

/** An amount in hundredths of the home currency, with every currency that had no rate and so is not included. */
data class HomeAmount(val minor: Long, val missingRates: Set<String>)

/**
 * Every rate known for a ledger: the rates the user entered and the rates used by transfers between currencies.
 * [rate] gives the latest rate dated on or before a day, for the pair or its inverse. It never invents a rate:
 * a pair with no rate on or before the day has none.
 */
class ExchangeRates(state: FinanceState) {
    private class Dated(val epochDay: Long, val order: Int, val rate: BigDecimal)

    private val byPair: Map<Pair<String, String>, List<Dated>>

    init {
        val all = mutableListOf<Triple<Pair<String, String>, Long, BigDecimal>>()
        state.exchangeRates.forEach { entered ->
            val base = ledgerCurrencyCodeOrNull(entered.base) ?: return@forEach
            val quote = ledgerCurrencyCodeOrNull(entered.quote) ?: return@forEach
            val rate = parseRate(entered.rate) ?: return@forEach
            if (base != quote) all += Triple(base to quote, entered.epochDay, rate)
        }
        state.transfers.forEach { transfer ->
            val rate = transferRate(state, transfer) ?: return@forEach
            all += Triple(referenceCurrency(state, transfer.fromAccount) to referenceCurrency(state, transfer.toAccount), transfer.epochDay, rate)
        }
        // Both directions; on one day the entry listed first (newest change) wins.
        byPair = all.withIndex()
            .flatMap { (index, entry) ->
                val (pair, day, rate) = entry
                listOf(
                    pair to Dated(day, index, rate),
                    (pair.second to pair.first) to Dated(day, index, BigDecimal.ONE.divide(rate, RATE_CONTEXT))
                )
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, rates) -> rates.sortedWith(compareBy<Dated> { it.epochDay }.thenBy { it.order }) }
    }

    /** 1 [from] = rate [to], dated on or before [epochDay]; 1 for the same currency; null when none is known. */
    fun rate(from: String, to: String, epochDay: Long): BigDecimal? {
        if (from == to) return BigDecimal.ONE
        val rates = byPair[from to to] ?: return null
        return rates.lastOrNull { it.epochDay <= epochDay }?.let { latest ->
            // Several on the latest day: the newest change, which sorts first among them.
            rates.first { it.epochDay == latest.epochDay }.rate
        }
    }

    /** [minor] hundredths of [from] in hundredths of [to], half-even; null when there is no rate. */
    fun convert(minor: Long, from: String, to: String, epochDay: Long): Long? {
        if (from == to) return minor
        val rate = rate(from, to, epochDay) ?: return null
        return BigDecimal.valueOf(minor).multiply(rate).setScale(0, RoundingMode.HALF_EVEN).longValueExact()
    }
}

/**
 * Net worth in the home currency on [asOf] (M-12, IAS 21): every asset and liability account's balance, each in its
 * own currency, converted at the rate of the report date. [balanceOf] gives an account's balance through a day
 * (LedgerTotals.balance or LedgerConversion.postedBalance).
 */
fun balanceSheetInHome(
    state: FinanceState,
    accounts: List<LedgerAccount>,
    balanceOf: (CanonicalId, Long) -> Long,
    asOf: LocalDate,
    rates: ExchangeRates = ExchangeRates(state)
): HomeAmount {
    val home = homeCurrency(state)
    val day = asOf.toEpochDay()
    var total = 0L
    val missing = sortedSetOf<String>()
    accounts.filter { it.accountClass == LedgerAccountClass.ASSET || it.accountClass == LedgerAccountClass.LIABILITY }.forEach { account ->
        val balance = balanceOf(account.id, day)
        if (balance == 0L) return@forEach
        val converted = rates.convert(balance, account.currency.code, home, day)
        if (converted == null) missing += account.currency.code else total = Math.addExact(total, converted)
    }
    return HomeAmount(total, missing)
}

/**
 * Income or spending in the home currency for the days [from]..[to] (M-12): each day's amount at that day's rate.
 * [dailyAmounts] gives an account's posted amount for each day in the range (LedgerTotals.dailyAmounts).
 * Returned as the debit-positive sum, so spending is positive and income negative.
 */
fun flowInHome(
    state: FinanceState,
    accounts: List<LedgerAccount>,
    accountClass: LedgerAccountClass,
    from: LocalDate,
    to: LocalDate,
    dailyAmounts: (CanonicalId, Long, Long) -> Map<Long, Long>,
    rates: ExchangeRates = ExchangeRates(state)
): HomeAmount {
    val home = homeCurrency(state)
    var total = 0L
    val missing = sortedSetOf<String>()
    accounts.filter { it.accountClass == accountClass }.forEach { account ->
        dailyAmounts(account.id, from.toEpochDay(), to.toEpochDay()).forEach { (day, amount) ->
            val converted = rates.convert(amount, account.currency.code, home, day)
            if (converted == null) missing += account.currency.code else total = Math.addExact(total, converted)
        }
    }
    return HomeAmount(total, missing)
}

private val RATE_CONTEXT = MathContext(20, RoundingMode.HALF_EVEN)
