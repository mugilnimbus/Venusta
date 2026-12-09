package com.venusta.app

import com.venusta.app.data.FinanceState
import com.venusta.app.domain.CanonicalId
import com.venusta.app.domain.JournalDraft
import com.venusta.app.domain.JournalSourceType
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.LocalDate
import java.util.TreeMap

/**
 * One ledger account's record postings in one calendar month, by day (debit positive). Saved as one encrypted row.
 * Openings and loan reconciliations are not in it: they are calculated from these totals (see [LedgerTotals]).
 */
@Serializable
internal data class MonthTotals(val accountId: String, val month: Int, val days: Map<Long, Long>) {
    @Transient val total: Long = days.values.fold(0L) { sum, minor -> Math.addExact(sum, minor) }
    val key: MonthKey get() = MonthKey(accountId, month)
}

internal data class MonthKey(val accountId: String, val month: Int)

/** The account-months one change writes and deletes. [rebuilt] is true when every total was calculated again. */
internal data class TotalsChange(val written: List<MonthTotals>, val deleted: List<MonthKey>, val rebuilt: Boolean) {
    val isEmpty: Boolean get() = written.isEmpty() && deleted.isEmpty()

    companion object {
        val NONE = TotalsChange(emptyList(), emptyList(), rebuilt = false)
    }
}

internal class TotalsUpdate(val totals: LedgerTotals, val change: TotalsChange)

/**
 * Monthly totals of every ledger account, so a balance reads at most one total per account-month instead of every
 * entry (ADR 0010, "Balances"). Immutable: [update] returns a new instance and shares what did not change, so a
 * failed save keeps the old totals.
 *
 * - Record postings (entries, transfers, group entries and settlements, loan starts and payments, investment
 *   entries) are kept as [MonthTotals].
 * - Account openings and loan reconciliations read other postings, so they are calculated again from the totals
 *   after every change. They are cheap: one per account and per reconciled loan.
 * - A change to the structure (accounts, categories, loans, investments, groups apart from their entries and
 *   settlements, the owner name or the currency) or to more than [MAX_INCREMENTAL] records rebuilds every total,
 *   as does any duplicate record ID. Otherwise only the changed records are converted: their old postings come out
 *   of their account-months and the new ones go in. A simple entry edit touches at most four account-months.
 *
 * Every balance equals the full conversion ([ledgerConversion]) of the same state.
 */
internal class LedgerTotals private constructor(
    private val months: Map<String, TreeMap<Int, MonthTotals>>,
    private val derived: Map<String, Map<Long, Long>>,
    private val zoneId: String
) {
    /** Sum of the account's postings dated on or before [throughEpochDay], openings and reconciliations included. */
    fun balance(accountId: CanonicalId, throughEpochDay: Long = Long.MAX_VALUE): Long =
        Math.addExact(posted(accountId.value, throughEpochDay), derivedThrough(accountId.value, throughEpochDay))

    /** The account's postings in one calendar month ([monthOf]), openings and reconciliations included. */
    fun movement(accountId: CanonicalId, month: Int): Long {
        val recorded = months[accountId.value]?.get(month)?.total ?: 0L
        val other = derived[accountId.value].orEmpty().entries
            .filter { monthOf(it.key) == month }
            .fold(0L) { sum, entry -> Math.addExact(sum, entry.value) }
        return Math.addExact(recorded, other)
    }

    /** The account's posted amount on each day of [fromEpochDay]..[toEpochDay] that has one, openings and reconciliations included. */
    fun dailyAmounts(accountId: CanonicalId, fromEpochDay: Long, toEpochDay: Long): Map<Long, Long> {
        val out = java.util.TreeMap<Long, Long>()
        if (fromEpochDay > toEpochDay) return out
        months[accountId.value]?.subMap(monthOf(fromEpochDay), true, monthOf(toEpochDay), true)?.values?.forEach { month ->
            month.days.forEach { (day, minor) -> if (day in fromEpochDay..toEpochDay) out[day] = Math.addExact(out[day] ?: 0L, minor) }
        }
        derived[accountId.value]?.forEach { (day, minor) -> if (day in fromEpochDay..toEpochDay) out[day] = Math.addExact(out[day] ?: 0L, minor) }
        out.values.removeAll { it == 0L }
        return out
    }

    /** Every saved month row, in a stable order. */
    fun months(): List<MonthTotals> = months.keys.sorted().flatMap { months.getValue(it).values }

    /** True when both hold the same record totals (the openings follow from them). */
    fun sameTotals(other: LedgerTotals): Boolean = months == other.months

    /**
     * The totals after [before] became [after]. [before] must be the state these totals were built from.
     * Pure: this instance does not change.
     */
    fun update(before: FinanceState, after: FinanceState): TotalsUpdate {
        if (before === after) return TotalsUpdate(this, TotalsChange.NONE)
        val changes = if (sameStructure(before, after)) recordChanges(before, after) else null
        val postings = changes?.let { RecordPostings.of(after, zoneId) } ?: return rebuildFrom(after)
        if (changes.isEmpty()) return TotalsUpdate(this, TotalsChange.NONE)

        val deltas = HashMap<MonthKey, HashMap<Long, Long>>()
        fun add(drafts: List<JournalDraft>, sign: Long) = drafts.forEach { draft ->
            val day = draft.moment.epochDay
            draft.postings.forEach { posting ->
                val days = deltas.getOrPut(MonthKey(posting.accountId.value, monthOf(day))) { HashMap() }
                days[day] = Math.addExact(days[day] ?: 0L, Math.multiplyExact(sign, posting.amount.minor))
            }
        }
        changes.forEach { (old, new) ->
            old?.let { add(postings.of(it), -1L) }
            new?.let { add(postings.of(it), 1L) }
        }

        val next = HashMap(months)
        val written = mutableListOf<MonthTotals>()
        val deleted = mutableListOf<MonthKey>()
        val copied = hashSetOf<String>()
        deltas.forEach { (key, delta) ->
            val oldMonth = months[key.accountId]?.get(key.month)
            val days = TreeMap(oldMonth?.days.orEmpty())
            delta.forEach { (day, minor) ->
                val sum = Math.addExact(days[day] ?: 0L, minor)
                if (sum == 0L) days.remove(day) else days[day] = sum
            }
            val newMonth = if (days.isEmpty()) null else MonthTotals(key.accountId, key.month, days)
            if (newMonth == oldMonth) return@forEach
            if (copied.add(key.accountId)) next[key.accountId] = TreeMap(months[key.accountId] ?: TreeMap())
            val accountMonths = next.getValue(key.accountId)
            if (newMonth == null) {
                accountMonths.remove(key.month)
                deleted += key
            } else {
                accountMonths[key.month] = newMonth
                written += newMonth
            }
        }
        // Only after every delta: one change can empty an account's last month and fill another month of it.
        copied.forEach { account -> if (next[account]?.isEmpty() == true) next.remove(account) }
        return TotalsUpdate(withDerived(after, next, zoneId), TotalsChange(written, deleted, rebuilt = false))
    }

    /** A full rebuild of [after], with the months that differ from these totals. */
    private fun rebuildFrom(after: FinanceState): TotalsUpdate {
        val rebuilt = rebuild(after, zoneId)
        val written = rebuilt.months.flatMap { (account, byMonth) ->
            byMonth.values.filter { months[account]?.get(it.month) != it }
        }
        val deleted = months.flatMap { (account, byMonth) ->
            byMonth.keys.filter { rebuilt.months[account]?.containsKey(it) != true }.map { MonthKey(account, it) }
        }
        return TotalsUpdate(rebuilt, TotalsChange(written, deleted, rebuilt = true))
    }

    private fun posted(accountId: String, throughEpochDay: Long): Long {
        val byMonth = months[accountId] ?: return 0L
        if (throughEpochDay == Long.MAX_VALUE) return byMonth.values.fold(0L) { sum, month -> Math.addExact(sum, month.total) }
        val last = monthOf(throughEpochDay)
        var sum = byMonth.headMap(last).values.fold(0L) { total, month -> Math.addExact(total, month.total) }
        byMonth[last]?.days?.forEach { (day, minor) -> if (day <= throughEpochDay) sum = Math.addExact(sum, minor) }
        return sum
    }

    private fun derivedThrough(accountId: String, throughEpochDay: Long): Long =
        derived[accountId].orEmpty().entries.fold(0L) { sum, entry ->
            if (entry.key <= throughEpochDay) Math.addExact(sum, entry.value) else sum
        }

    companion object {
        /** Above this many changed records, a full rebuild is cheaper than converting each record twice. */
        const val MAX_INCREMENTAL = 2_000

        /** Calendar month index: year * 12 + month - 1. Days outside LocalDate's range clamp to its ends. */
        fun monthOf(epochDay: Long): Int {
            val date = LocalDate.ofEpochDay(epochDay.coerceIn(MIN_DAY, MAX_DAY))
            return date.year * 12 + date.monthValue - 1
        }

        /** Converts every record once. */
        fun rebuild(state: FinanceState, zoneId: String = "UTC"): LedgerTotals {
            val conversion = ledgerConversion(state, zoneId)
            val months = HashMap<String, TreeMap<Int, MonthTotals>>()
            val days = HashMap<MonthKey, TreeMap<Long, Long>>()
            val derived = HashMap<String, HashMap<Long, Long>>()
            conversion.transactions.forEach { draft ->
                val day = draft.moment.epochDay
                val isDerived = draft.sourceType == JournalSourceType.OPENING_BALANCE || draft.sourceType == JournalSourceType.ADJUSTMENT
                draft.postings.forEach { posting ->
                    val account = posting.accountId.value
                    val target = if (isDerived) derived.getOrPut(account) { HashMap() }
                    else days.getOrPut(MonthKey(account, monthOf(day))) { TreeMap() }
                    target[day] = Math.addExact(target[day] ?: 0L, posting.amount.minor)
                }
            }
            days.forEach { (key, byDay) ->
                byDay.values.removeAll { it == 0L }
                if (byDay.isNotEmpty()) months.getOrPut(key.accountId) { TreeMap() }[key.month] = MonthTotals(key.accountId, key.month, byDay)
            }
            derived.values.forEach { byDay -> byDay.values.removeAll { it == 0L } }
            return LedgerTotals(months, derived, zoneId)
        }

        /** Totals read back from their rows; the openings and reconciliations are calculated again from [state]. */
        fun restore(state: FinanceState, saved: List<MonthTotals>, zoneId: String = "UTC"): LedgerTotals {
            val months = HashMap<String, TreeMap<Int, MonthTotals>>()
            saved.forEach { month -> months.getOrPut(month.accountId) { TreeMap() }[month.month] = month }
            return withDerived(state, months, zoneId)
        }

        private fun withDerived(state: FinanceState, months: Map<String, TreeMap<Int, MonthTotals>>, zoneId: String): LedgerTotals {
            val base = LedgerTotals(months, emptyMap(), zoneId)
            val drafts = RecordPostings.of(state, zoneId)?.derived { account, through -> base.posted(account.value, through) }.orEmpty()
            val derived = HashMap<String, HashMap<Long, Long>>()
            drafts.forEach { draft ->
                draft.postings.forEach { posting ->
                    val byDay = derived.getOrPut(posting.accountId.value) { HashMap() }
                    byDay[draft.moment.epochDay] = Math.addExact(byDay[draft.moment.epochDay] ?: 0L, posting.amount.minor)
                }
            }
            derived.values.forEach { byDay -> byDay.values.removeAll { it == 0L } }
            return LedgerTotals(months, derived, zoneId)
        }

        private val MIN_DAY = LocalDate.MIN.toEpochDay()
        private val MAX_DAY = LocalDate.MAX.toEpochDay()

        /** Everything the postings of a non-structural record read, apart from the record itself. */
        private fun sameStructure(before: FinanceState, after: FinanceState): Boolean =
            before.ownerName == after.ownerName &&
                before.currencyCode == after.currencyCode &&
                before.financialAccounts == after.financialAccounts &&
                before.categories == after.categories &&
                before.loans == after.loans &&
                before.investments == after.investments &&
                (before.groups === after.groups || groupShapes(before) == groupShapes(after)) &&
                // build() posts only the first group of a repeated group ID, so such a state always rebuilds.
                after.groups.distinctBy { it.id }.size == after.groups.size

        private fun groupShapes(state: FinanceState) = state.groups.map { it.copy(expenses = emptyList(), settlements = emptyList()) }

        /** The records that differ, as (before, after) pairs; null for a duplicate ID or too many changes. */
        private fun recordChanges(before: FinanceState, after: FinanceState): List<Pair<LedgerRecord?, LedgerRecord?>>? {
            val out = mutableListOf<Pair<LedgerRecord?, LedgerRecord?>>()
            val ok = diff(before.transactions, after.transactions, out) { LedgerRecord.Entry(it) } &&
                diff(before.transfers, after.transfers, out) { LedgerRecord.Transfer(it) } &&
                diff(before.loanPayments, after.loanPayments, out) { LedgerRecord.Payment(it) } &&
                diff(before.investmentEntries, after.investmentEntries, out) { LedgerRecord.InvestmentMove(it) } &&
                (before.groups === after.groups || (
                    diff(groupEntries(before), groupEntries(after), out) { it } &&
                        diff(groupSettlements(before), groupSettlements(after), out) { it }
                    ))
            return out.takeIf { ok && it.size <= MAX_INCREMENTAL }
        }

        private fun groupEntries(state: FinanceState): List<LedgerRecord> =
            state.groups.flatMap { group -> group.expenses.map { LedgerRecord.GroupEntry(group.id, it) } }

        private fun groupSettlements(state: FinanceState): List<LedgerRecord> =
            state.groups.flatMap { group -> group.settlements.map { LedgerRecord.GroupSettlement(group.id, it) } }

        /** Adds the records of one list that differ by ID. Returns false when either list repeats an ID. */
        private inline fun <T : Any> diff(
            before: List<T>,
            after: List<T>,
            out: MutableList<Pair<LedgerRecord?, LedgerRecord?>>,
            wrap: (T) -> LedgerRecord
        ): Boolean {
            if (before === after) return true
            val old = HashMap<String, LedgerRecord>(before.size * 2)
            before.forEach { item -> val record = wrap(item); if (old.put(record.id, record) != null) return false }
            val seen = HashSet<String>(after.size * 2)
            after.forEach { item ->
                val record = wrap(item)
                if (!seen.add(record.id)) return false
                val previous = old.remove(record.id)
                if (previous != record) out += previous to record
            }
            old.values.forEach { out += it to null }
            return true
        }
    }
}
