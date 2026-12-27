package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Accounts in any currency (docs/MONEY_MODEL.md sections 2, 4 and 7; rules M-02, M-03, M-12). Every amount stays in
 * hundredths of its own currency. Money changes currency only inside an entry, at the two amounts of that entry.
 */

/** The currency of the profile: the home currency. */
fun homeCurrency(state: FinanceState): String = ledgerCurrencyCodeOrNull(state.currencyCode) ?: state.currencyCode

/** The currency an account holds: its own valid ISO 4217 code, or the home currency. */
fun accountCurrency(state: FinanceState, account: FinancialAccount?): String =
    account?.currencyCode?.let(::ledgerCurrencyCodeOrNull) ?: homeCurrency(state)

/** The currency of the account a record refers to; unknown references use the home currency. */
fun referenceCurrency(state: FinanceState, reference: String): String = state.financialAccounts.currencyOf(reference, homeCurrency(state))

/** The currency of the account named [reference], by ID and then by name ignoring case, or [home]. */
fun List<FinancialAccount>.currencyOf(reference: String, home: String): String =
    (firstOrNull { it.id == reference } ?: firstOrNull { it.name.equals(reference, true) })?.currencyCode?.let(::ledgerCurrencyCodeOrNull) ?: home

/**
 * What an account paid or received for [amountMinor] of [currency]: the same amount when the account holds that currency,
 * otherwise [entered], the real amount in the account's currency. Null while that amount is not entered.
 */
fun accountAmount(state: FinanceState, reference: String, currency: String, amountMinor: Long, entered: Long?): Long? =
    if (referenceCurrency(state, reference) == currency) amountMinor else entered?.takeIf { it > 0 }

/** What arrives in the destination account. Null while it is not entered: until then the transfer moves no money. */
fun transferReceivedMinor(state: FinanceState, transfer: AccountTransfer): Long? =
    accountAmount(state, transfer.toAccount, referenceCurrency(state, transfer.fromAccount), transfer.amountMinor, transfer.receivedMinor)

/** The rate that two amounts of one entry give: 1 unit of [amountMinor] = rate units of [otherMinor]. */
fun exchangeRate(amountMinor: Long, otherMinor: Long): BigDecimal? =
    if (amountMinor <= 0 || otherMinor <= 0) null
    else BigDecimal.valueOf(otherMinor).divide(BigDecimal.valueOf(amountMinor), 6, RoundingMode.HALF_EVEN).stripTrailingZeros()

/** [amountMinor] at [rate], rounded half-even to hundredths of the other currency. Null when the result is not a usable amount. */
fun atRate(amountMinor: Long, rate: BigDecimal): Long? =
    BigDecimal.valueOf(amountMinor).multiply(rate).setScale(0, RoundingMode.HALF_EVEN)
        .takeIf { it.signum() > 0 && it < BigDecimal.valueOf(Long.MAX_VALUE) }?.toLong()

/** A positive decimal rate written with a dot, or null. */
fun parseRate(text: String): BigDecimal? =
    text.trim().takeIf { it.matches(Regex("""\d{1,12}(\.\d{1,12})?""")) }?.toBigDecimal()?.takeIf { it.signum() > 0 }

/** One figure in several currencies, such as "€55.00 and ₹500.00". The first one always shows, the others when they are not zero. */
fun moneyInEach(figures: List<Pair<String, Long>>, show: (Long, String) -> String = { minor, currency -> money(minor, currency) }): String =
    figures.filterIndexed { index, (_, minor) -> index == 0 || minor != 0L }.joinToString(" and ") { (currency, minor) -> show(minor, currency) }
