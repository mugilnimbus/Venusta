package com.venusta.app.ledger

import com.venusta.app.data.BusinessLedgerScope
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentKind
import java.math.BigInteger
import java.time.LocalDate

data class InvestmentSummary(
    val investment: Investment,
    val costBasisMinor: Long,
    val currentValueMinor: Long,
    val realizedGainMinor: Long,
    val businessCashMinor: Long,
    val businessProfitMinor: Long,
    val businessAssetsMinor: Long,
    val businessLiabilitiesMinor: Long,
    val paidInCapitalMinor: Long,
    val distributionsMinor: Long,
    val ownerSalaryMinor: Long
) {
    val unrealizedGainMinor: Long get() = currentValueMinor - costBasisMinor
    /** Standard investment return excludes owner salary, which is compensation rather than a distribution. */
    val totalReturnMinor: Long get() = currentValueMinor + distributionsMinor - paidInCapitalMinor
    val roiPercent: Double get() = if (paidInCapitalMinor == 0L) 0.0 else totalReturnMinor * 100.0 / paidInCapitalMinor
    val moic: Double get() = if (paidInCapitalMinor == 0L) 0.0 else (currentValueMinor + distributionsMinor).toDouble() / paidInCapitalMinor
}

/** What all investments together are worth, cost and returned. */
data class InvestmentTotals(val currentValueMinor: Long, val costBasisMinor: Long, val paidInCapitalMinor: Long, val totalReturnMinor: Long)

fun List<InvestmentSummary>.totals() = InvestmentTotals(
    currentValueMinor = sumExact { it.currentValueMinor }, costBasisMinor = sumExact { it.costBasisMinor },
    paidInCapitalMinor = sumExact { it.paidInCapitalMinor }, totalReturnMinor = sumExact { it.totalReturnMinor }
)

fun businessBook(book: PersonalBook, investmentId: String) =
    BusinessBook(book.state.investmentEntries.filter { it.investmentId == investmentId }, book.home)

fun investmentSummaries(book: PersonalBook, asOf: LocalDate): List<InvestmentSummary> = book.state.investments.map { investmentSummary(book, it, asOf) }

fun investmentSummary(book: PersonalBook, investment: Investment, asOf: LocalDate): InvestmentSummary {
    fun balance(key: AccountKey) = book.journal.accounts.filter { it.key == key }.sumExact { book.journal.balance(it, asOf) }
    val holding = book.journal.changes(book.holding(investment.id)).map { (entry, change) -> entry.epochDay to change }.filter { it.first <= asOf.toEpochDay() }
    val contributed = holding.filter { it.second > 0 }.sumExact { it.second }
    val disposed = contributed - holding.sumExact { it.second }
    val basis = (contributed - disposed).coerceAtLeast(0L)
    val fees = balance(AccountKey.InvestmentFees(investment.id))
    val dividends = -balance(AccountKey.Dividends(investment.id))
    val gain = -balance(AccountKey.InvestmentGain(investment.id))
    val business = businessBook(book, investment.id)
    val profit = business.profit(asOf)
    return InvestmentSummary(
        investment = investment,
        costBasisMinor = basis,
        currentValueMinor = valuedAt(book.state, investment, holding, asOf) ?: derivedValue(investment, basis, profit, dividends),
        realizedGainMinor = gain - fees,
        businessCashMinor = business.moneyByAccount(asOf).values.sumExact { it },
        businessProfitMinor = profit,
        businessAssetsMinor = business.assets(asOf).coerceAtLeast(0L),
        businessLiabilitiesMinor = business.debt(asOf).coerceAtLeast(0L),
        paidInCapitalMinor = contributed + fees,
        distributionsMinor = dividends + disposed + gain,
        ownerSalaryMinor = -balance(AccountKey.OwnerSalary(investment.id))
    )
}

/** Without a valuation: the cost, and for a startup also the owner's part of the profit that is still in the business. */
private fun derivedValue(investment: Investment, basis: Long, profit: Long, dividends: Long): Long {
    if (investment.kind != InvestmentKind.STARTUP) return basis
    // The cost is already the user's own capital, so ownership applies only to the profit of the whole company.
    val ownersProfit = if (investment.ledgerScope == BusinessLedgerScope.WHOLE_COMPANY) profit * investment.ownershipBps / 10_000L else profit
    return (basis + ownersProfit - dividends).coerceAtLeast(0L)
}

/** The latest valuation, less the part sold since, plus the capital added since; null without a valuation. [holding] is the cost by day. */
private fun valuedAt(state: FinanceState, investment: Investment, holding: List<Pair<Long, Long>>, asOf: LocalDate): Long? {
    val valuation = state.investmentValuations.filter { it.investmentId == investment.id && it.epochDay <= asOf.toEpochDay() }.maxByOrNull { it.epochDay } ?: return null
    val (until, later) = holding.partition { it.first <= valuation.epochDay }
    val basisThen = until.sumExact { it.second }.coerceAtLeast(0L)
    val added = later.filter { it.second > 0 }.sumExact { it.second }
    if (basisThen == 0L) return added
    val left = (basisThen + later.filter { it.second < 0 }.sumExact { it.second }).coerceAtLeast(0L)
    // The part left is at most the whole, so the result always fits.
    return BigInteger.valueOf(valuation.valueMinor).multiply(BigInteger.valueOf(left)).divide(BigInteger.valueOf(basisThen)).toLong() + added
}

fun investmentCsv(state: FinanceState, investmentId: String, start: LocalDate, end: LocalDate): String = buildString {
    appendLine("date,type,category,amount_minor,basis_minor,principal_minor,personal_account,business_account,counterparty,note,attachments")
    state.investmentEntries.filter { it.investmentId == investmentId && it.epochDay in start.toEpochDay()..end.toEpochDay() }
        .sortedBy { it.epochDay }.forEach { entry ->
            fun cell(value: Any?): String = "\"${value?.toString().orEmpty().replace("\"", "\"\"")}\""
            appendLine(listOf(
                LocalDate.ofEpochDay(entry.epochDay), entry.type.name, entry.category, entry.amountMinor,
                entry.basisMinor, entry.principalMinor, entry.personalAccountId.orEmpty(), entry.investmentAccountId.orEmpty(),
                entry.counterparty, entry.note, entry.attachments.joinToString("; ") { it.fileName }
            ).joinToString(",") { cell(it) })
        }
}
