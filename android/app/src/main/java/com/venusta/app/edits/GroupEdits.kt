package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import com.venusta.app.data.UserResponse
import com.venusta.app.ledger.accountAmount
import com.venusta.app.ledger.homeCurrency
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Shared groups, their entries and settlements. */
class GroupEdits(private val ledger: LedgerWriter, private val currentUser: () -> UserResponse? = { null }) {
    fun createGroup(name: String, members: List<String>) {
        val cleanName = name.trim()
        val owner = ledger.state.ownerName
        val cleanMembers = (listOf(owner) + members.map(String::trim)).filter(String::isNotBlank).distinct()
        if (cleanName.isBlank() || cleanMembers.isEmpty()) return
        val cloudUser = currentUser()
        val group = FriendGroup(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            members = cleanMembers,
            memberAccounts = cloudUser?.let { listOf(GroupMemberAccount(it.id, it.username, it.displayName)) }.orEmpty()
        )
        ledger.update(listOf(savedInGroup("GROUP", group.id, group.id, group))) { it.copy(groups = it.groups + group) }
    }

    fun deleteGroup(id: String) {
        ledger.update(listOf(deletedInGroup("GROUP", id, id))) { state ->
            state.copy(groups = state.groups.filterNot { it.id == id })
        }
    }

    fun saveSharedEntry(
        groupId: String,
        id: String? = null,
        title: String,
        amountMinor: Long,
        type: TransactionType,
        category: String,
        account: String,
        paidBy: String,
        participants: List<String>,
        date: LocalDate,
        note: String,
        attachments: List<EntryAttachment> = emptyList(),
        accountAmountMinor: Long? = null
    ) {
        if (title.isBlank() || amountMinor <= 0 || participants.isEmpty()) return
        val group = ledger.state.groups.firstOrNull { it.id == groupId } ?: return
        fun userIdFor(displayName: String): String? = group.memberAccounts.firstOrNull { it.displayName == displayName }?.userId
            ?: currentUser()?.takeIf { it.displayName == displayName }?.id
        val home = homeCurrency(ledger.state)
        if (paidBy == ledger.state.ownerName && accountAmount(ledger.state, account, home, amountMinor, accountAmountMinor) == null) return
        // Another member's payment keeps the amount that member entered.
        val accountAmount = if (paidBy == ledger.state.ownerName) accountAmountMinor else group.expenses.firstOrNull { it.id == id && it.paidBy == paidBy && it.amountMinor == amountMinor }?.accountAmountMinor
        val expense = SharedExpense(
            id = id ?: UUID.randomUUID().toString(), title = title.trim(), amountMinor = amountMinor, paidBy = paidBy,
            participants = participants.distinct(), epochDay = date.toEpochDay(), note = note.trim(), type = type,
            category = category, account = account, attachments = attachments.take(3),
            paidByUserId = userIdFor(paidBy), participantUserIds = participants.mapNotNull(::userIdFor).distinct(), accountAmountMinor = accountAmount
        )
        ledger.update(listOf(savedInGroup("GROUP_EXPENSE", expense.id, groupId, expense))) { state ->
            state.copy(groups = state.groups.map { group ->
                if (group.id == groupId) group.copy(expenses = listOf(expense) + group.expenses.filterNot { it.id == expense.id }) else group
            })
        }
    }

    fun addSharedExpense(groupId: String, title: String, amountMinor: Long, paidBy: String, participants: List<String>, date: LocalDate, note: String) =
        saveSharedEntry(groupId, title = title, amountMinor = amountMinor, type = TransactionType.EXPENSE, category = "Other", account = DEFAULT_BANK_ACCOUNT_ID, paidBy = paidBy, participants = participants, date = date, note = note)

    fun deleteSharedEntry(groupId: String, id: String) {
        ledger.update(listOf(deletedInGroup("GROUP_EXPENSE", id, groupId))) { current ->
            current.copy(groups = current.groups.map { group -> if (group.id == groupId) group.copy(expenses = group.expenses.filterNot { it.id == id }) else group })
        }
    }

    fun saveSettlement(groupId: String, id: String? = null, from: String, to: String, amountMinor: Long, date: LocalDate = LocalDate.now(), account: String? = null, accountAmountMinor: Long? = null) {
        if (amountMinor <= 0 || from == to) return
        val group = ledger.state.groups.firstOrNull { it.id == groupId } ?: return
        fun userIdFor(displayName: String): String? = group.memberAccounts.firstOrNull { it.displayName == displayName }?.userId
            ?: currentUser()?.takeIf { it.displayName == displayName }?.id
        val ownAccount = account?.takeIf { ledger.state.ownerName == from || ledger.state.ownerName == to }
        if (ownAccount != null && accountAmount(ledger.state, ownAccount, homeCurrency(ledger.state), amountMinor, accountAmountMinor) == null) return
        val settlement = Settlement(
            id ?: UUID.randomUUID().toString(), from, to, amountMinor, date.toEpochDay(),
            fromUserId = userIdFor(from), toUserId = userIdFor(to),
            account = ownAccount, accountAmountMinor = accountAmountMinor.takeIf { ownAccount != null }
        )
        ledger.update(listOf(savedInGroup("SETTLEMENT", settlement.id, groupId, settlement))) { state ->
            state.copy(groups = state.groups.map { group ->
                if (group.id == groupId) group.copy(settlements = listOf(settlement) + group.settlements.filterNot { it.id == settlement.id }) else group
            })
        }
    }

    fun addSettlement(groupId: String, from: String, to: String, amountMinor: Long, account: String?, accountAmountMinor: Long?) =
        saveSettlement(groupId, from = from, to = to, amountMinor = amountMinor, account = account, accountAmountMinor = accountAmountMinor)

    fun deleteSettlement(groupId: String, id: String) {
        ledger.update(listOf(deletedInGroup("SETTLEMENT", id, groupId))) { current ->
            current.copy(groups = current.groups.map { group -> if (group.id == groupId) group.copy(settlements = group.settlements.filterNot { it.id == id }) else group })
        }
    }
}
