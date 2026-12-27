package com.venusta.app.ledger

import com.venusta.app.data.Debt
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import java.time.LocalDate

/**
 * The book of one shared group. Each member has one account: positive when the group owes the member.
 * A shared entry gives the payer the full amount and takes each participant's share, so it adds up to zero.
 */
class GroupBook(private val group: FriendGroup, private val currency: String) {
    val journal = Journal(group.expenses.map(::entry) + group.settlements.map(::settlement))

    /** Every member's balance at the end of [day]. */
    fun balances(day: LocalDate): Map<String, Long> {
        val names = group.members + journal.accounts.map { (it.key as AccountKey.Member).name }
        return names.distinct().associateWith { journal.balance(account(it), day) }
    }

    /** The fewest payments that settle the group on [day]. */
    fun debts(day: LocalDate): List<Debt> {
        val balances = balances(day)
        val owing = ArrayDeque(balances.filterValues { it < 0 }.map { it.key to -it.value })
        val owed = ArrayDeque(balances.filterValues { it > 0 }.map { it.key to it.value })
        return buildList {
            while (owing.isNotEmpty() && owed.isNotEmpty()) {
                val (from, debt) = owing.removeFirst()
                val (to, credit) = owed.removeFirst()
                val amount = minOf(debt, credit)
                add(Debt(from, to, amount))
                if (debt > amount) owing.addFirst(from to debt - amount)
                if (credit > amount) owed.addFirst(to to credit - amount)
            }
        }
    }

    private fun entry(entry: SharedExpense): JournalEntry {
        val direction = if (entry.type == TransactionType.EXPENSE) 1L else -1L
        return JournalEntry(
            RecordRef(RecordKind.GROUP_ENTRY, entry.id, group.id), entry.epochDay, entry.title,
            listOf(member(group.payer(entry), direction * entry.amountMinor)) +
                group.shares(entry).map { (name, share) -> member(name, -direction * share) }
        )
    }

    private fun settlement(settlement: Settlement) = JournalEntry(
        RecordRef(RecordKind.SETTLEMENT, settlement.id, group.id), settlement.epochDay, "${settlement.from} paid ${settlement.to}",
        listOf(
            member(group.currentName(settlement.from, settlement.fromUserId), settlement.amountMinor),
            member(group.currentName(settlement.to, settlement.toUserId), -settlement.amountMinor)
        )
    )

    private fun account(name: String) = LedgerAccount(AccountKey.Member(group.id, name), AccountKind.ASSET, currency)
    private fun member(name: String, amount: Long) = Posting(account(name), amount)
}

/** The member's name now; the name in a record can be older. */
internal fun FriendGroup.currentName(recordedName: String, userId: String?): String =
    userId?.let { id -> memberAccounts.firstOrNull { it.userId == id }?.displayName } ?: recordedName

internal fun FriendGroup.payer(entry: SharedExpense): String = currentName(entry.paidBy, entry.paidByUserId)

/**
 * Each participant's part of a shared entry; without participants it is all the payer's.
 * Minor units that do not divide evenly go to the first names in the alphabet, one each.
 */
internal fun FriendGroup.shares(entry: SharedExpense): Map<String, Long> {
    val names = if (entry.participantUserIds.size != entry.participants.size) entry.participants
    else entry.participants.zip(entry.participantUserIds) { name, userId -> currentName(name, userId) }
    if (names.isEmpty()) return mapOf(payer(entry) to entry.amountMinor)
    val base = entry.amountMinor / names.size
    val remainder = entry.amountMinor % names.size
    return names.sorted().withIndex().groupBy({ it.value }, { base + if (it.index < remainder) 1L else 0L }).mapValues { (_, parts) -> parts.sum() }
}
