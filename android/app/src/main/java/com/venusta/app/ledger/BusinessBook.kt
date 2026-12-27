package com.venusta.app.ledger

import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import java.time.LocalDate

/** The accounts of a business. */
sealed interface BusinessKey : AccountKey {
    /** The money in one business account; null for entries that name none. */
    data class Money(val accountId: String?) : BusinessKey
    data object Assets : BusinessKey
    data object Debt : BusinessKey
    /** What the owner put in, less what the owner took out. */
    data object OwnerCapital : BusinessKey
    data object Revenue : BusinessKey
    data class Costs(val category: String) : BusinessKey
    data object OwnerSalary : BusinessKey
    data object LoanInterest : BusinessKey
    data object AssetGain : BusinessKey
}

/** Profit, loss and cash flow of a business from one day to another. */
data class BusinessPeriod(
    val revenueMinor: Long, val costsMinor: Long, val assetGainMinor: Long,
    val operatingCashMinor: Long, val investingCashMinor: Long, val financingCashMinor: Long,
    val cashInMinor: Long, val cashOutMinor: Long,
    val costsByCategory: Map<String, Long>
) {
    val profitMinor: Long get() = revenueMinor + assetGainMinor - costsMinor
}

/** The book of one investment as a business, apart from the user's own money (docs/MONEY_MODEL.md section 10). */
class BusinessBook(entries: List<InvestmentEntry>, private val currency: String) {
    val journal = Journal(entries.mapNotNull(::entry))

    /** The money in every business account at the end of [day], by account ID. */
    fun moneyByAccount(day: LocalDate): Map<String, Long> = journal.accounts.mapNotNull { account ->
        (account.key as? BusinessKey.Money)?.accountId?.let { it to journal.balance(account, day) }
    }.toMap()

    fun assets(day: LocalDate): Long = journal.balance(account(BusinessKey.Assets), day)
    fun debt(day: LocalDate): Long = -journal.balance(account(BusinessKey.Debt), day)
    fun profit(day: LocalDate): Long = -journal.accounts.filter { it.kind == AccountKind.INCOME || it.kind == AccountKind.EXPENSE }.sumExact { journal.balance(it, day) }

    fun period(start: LocalDate, end: LocalDate): BusinessPeriod {
        val entries = journal.entries.filter { it.epochDay in start.toEpochDay()..end.toEpochDay() }
        val postings = entries.flatMap { it.postings }
        fun sum(matches: (AccountKey) -> Boolean) = postings.filter { matches(it.account.key) }.sumExact { it.amountMinor }
        val moneyByEntry = entries.map { entry -> entry.postings.filter { it.account.key is BusinessKey.Money }.sumExact { it.amountMinor } }
        val revenue = -sum { it == BusinessKey.Revenue }
        val costs = sum { it is BusinessKey.Costs || it == BusinessKey.OwnerSalary || it == BusinessKey.LoanInterest }
        return BusinessPeriod(
            revenueMinor = revenue, costsMinor = costs, assetGainMinor = -sum { it == BusinessKey.AssetGain },
            operatingCashMinor = revenue - costs,
            investingCashMinor = -sum { it == BusinessKey.Assets || it == BusinessKey.AssetGain },
            financingCashMinor = -sum { it == BusinessKey.Debt || it == BusinessKey.OwnerCapital },
            cashInMinor = moneyByEntry.filter { it > 0 }.sumExact { it }, cashOutMinor = -moneyByEntry.filter { it < 0 }.sumExact { it },
            costsByCategory = postings.mapNotNull { posting -> (posting.account.key as? BusinessKey.Costs)?.let { it.category to posting.amountMinor } }
                .groupBy({ it.first }, { it.second }).mapValues { (_, amounts) -> amounts.sumExact { it } }
        )
    }

    private fun entry(item: InvestmentEntry): JournalEntry? {
        val amount = item.amountMinor
        val money = BusinessKey.Money(item.investmentAccountId)
        val postings: List<Pair<BusinessKey, Long>> = when (item.type) {
            InvestmentEntryType.CONTRIBUTION -> listOf(money to amount, BusinessKey.OwnerCapital to -amount)
            InvestmentEntryType.DIVIDEND, InvestmentEntryType.CAPITAL_RETURN -> listOf(money to -amount, BusinessKey.OwnerCapital to amount)
            InvestmentEntryType.OPERATING_INCOME -> listOf(money to amount, BusinessKey.Revenue to -amount)
            InvestmentEntryType.OPERATING_EXPENSE -> listOf(money to -amount, BusinessKey.Costs(item.category.ifBlank { "Other" }) to amount)
            InvestmentEntryType.OWNER_SALARY -> listOf(money to -amount, BusinessKey.OwnerSalary to amount)
            InvestmentEntryType.ASSET_PURCHASE -> listOf(money to -amount, BusinessKey.Assets to amount)
            InvestmentEntryType.ASSET_SALE -> listOf(money to amount, BusinessKey.Assets to -item.basisMinor, BusinessKey.AssetGain to item.basisMinor - amount)
            InvestmentEntryType.BUSINESS_LOAN_RECEIVED -> listOf(money to amount, BusinessKey.Debt to -amount)
            InvestmentEntryType.BUSINESS_LOAN_PAYMENT ->
                listOf(money to -amount, BusinessKey.Debt to item.principalMinor, BusinessKey.LoanInterest to amount - item.principalMinor)
            InvestmentEntryType.BUSINESS_TRANSFER -> listOf(money to -amount, BusinessKey.Money(item.toInvestmentAccountId) to amount)
            // These are between the user and another investor. The business itself does not change.
            InvestmentEntryType.INVESTMENT_SALE, InvestmentEntryType.INVESTMENT_FEE -> return null
        }
        return JournalEntry(
            RecordRef(RecordKind.INVESTMENT_ENTRY, item.id), item.epochDay, item.type.label,
            postings.filter { it.second != 0L }.map { (key, change) -> Posting(account(key), change) }
        )
    }

    private fun account(key: BusinessKey) = LedgerAccount(
        key, when (key) {
            is BusinessKey.Money, BusinessKey.Assets -> AccountKind.ASSET
            BusinessKey.Debt -> AccountKind.LIABILITY
            BusinessKey.OwnerCapital -> AccountKind.EQUITY
            BusinessKey.Revenue, BusinessKey.AssetGain -> AccountKind.INCOME
            is BusinessKey.Costs, BusinessKey.OwnerSalary, BusinessKey.LoanInterest -> AccountKind.EXPENSE
        }, currency
    )
}
